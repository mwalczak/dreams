use std::{
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{
    Json, Router,
    body::Body,
    extract::{DefaultBodyLimit, Request as AxumRequest, State},
    http::{Method, Request, StatusCode, header},
    response::{IntoResponse, Response},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use dreams_api::{
    AppState, app, auth::AllowedEmails, google::GoogleAuth, oauth::Clients, pmo::Pmo, ratelimit::RateLimiter,
    sealed::Sealer,
};
use http_body_util::BodyExt;
use jsonwebtoken::{
    Algorithm, EncodingKey, Header, encode,
    jwk::{Jwk, JwkSet},
};
use serde_json::{Value, json};
use sqlx::{PgPool, postgres::PgPoolOptions};
use tower::ServiceExt;

const CLIENT_ID: &str = "test-client.apps.googleusercontent.com";
const CHAT: &str = "https://chatgpt.com/oauth/client.json";
const CHAT_BACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
/// The PKCE pair of RFC 7636.
const VERIFIER: &str = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
const CHALLENGE: &str = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
/// Stands in for Google's signing key.
const TEST_KEY: &[u8] = include_bytes!("fixtures/test-google-key.pem");
const DREAM: &str = "00000000-0000-4000-8000-000000000001";
const OTHER: &str = "00000000-0000-4000-8000-000000000002";

fn state(db: PgPool, allowed: &str) -> AppState {
    let mut jwk = Jwk::from_encoding_key(&EncodingKey::from_rsa_pem(TEST_KEY).unwrap(), Algorithm::RS256).unwrap();
    jwk.common.key_id = Some("test-kid".to_owned());
    AppState {
        db,
        public_url: Some("https://dreams.test".to_owned()),
        allowed: AllowedEmails::new(allowed),
        rate_limiter: Arc::new(RateLimiter::new(0)),
        google: Some(Arc::new(GoogleAuth::with_keys(CLIENT_ID.to_owned(), JwkSet { keys: vec![jwk] }))),
        sealer: Sealer::new([7; 32]),
        pmo: None,
        clients: Arc::new(Clients::Fixed(vec![
            serde_json::from_value(json!({
                "client_id": CHAT, "client_name": "Chat <Test>", "redirect_uris": [CHAT_BACK],
            }))
            .unwrap(),
        ])),
    }
}

struct TestApp {
    router: Router,
    db: PgPool,
}

impl TestApp {
    fn new(db: PgPool) -> Self {
        Self::with_pmo(db, None)
    }

    fn with_pmo(db: PgPool, pmo: Option<Pmo>) -> Self {
        let state = AppState { pmo: pmo.map(Arc::new), ..state(db.clone(), "ola@example.com, jan@example.com") };
        Self { router: app(state), db }
    }

    async fn call(&self, method: Method, path: &str, token: &str, body: Value) -> (StatusCode, Value) {
        let request = Request::builder()
            .method(method)
            .uri(path)
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "application/json")
            .body(if body.is_null() { Body::empty() } else { Body::from(body.to_string()) })
            .unwrap();
        let response = self.router.clone().oneshot(request).await.unwrap();
        let status = response.status();
        assert_eq!(response.headers()[header::CACHE_CONTROL], "no-store");
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap_or(Value::Null))
    }

    async fn get(&self, path: &str, token: &str) -> Value {
        let (status, body) = self.call(Method::GET, path, token, Value::Null).await;
        assert_eq!(status, StatusCode::OK, "{path}: {body}");
        body
    }

    async fn post(&self, path: &str, token: &str, body: Value) -> Value {
        let (status, body) = self.call(Method::POST, path, token, body).await;
        assert_eq!(status, StatusCode::OK, "{path}: {body}");
        body
    }

    async fn sign_in(&self, email: &str) -> String {
        let answer = self.post("/v1/auth/google", "", json!({ "id_token": id_token(email, json!({})) })).await;
        answer["session"]["token"].as_str().unwrap().to_owned()
    }

    /// What is in the journal, by kinds of records.
    async fn journal(&self, token: &str) -> Value {
        let mut journal = json!({ "dreams": [], "notes": [], "feelings": [], "elements": [], "occurrences": [] });
        for record in self.get("/v1/sync", token).await["records"].as_array().unwrap() {
            let mut body = record["body"].clone();
            body["id"] = record["id"].clone();
            journal[format!("{}s", record["kind"].as_str().unwrap())].as_array_mut().unwrap().push(body);
        }
        journal
    }

    async fn push(&self, token: &str, records: Value) -> Value {
        self.post("/v1/sync", token, json!({ "records": records })).await
    }
}

/// A Google ID token for `email`, signed with the test key; `changes` overrides claims.
fn id_token(email: &str, changes: Value) -> String {
    let now = chrono::Utc::now().timestamp();
    let mut claims = json!({
        "iss": "https://accounts.google.com", "aud": CLIENT_ID, "sub": format!("google-{email}"),
        "email": email, "email_verified": true, "name": "Ola", "iat": now, "exp": now + 3600,
    });
    for (k, v) in changes.as_object().unwrap() {
        claims[k] = v.clone();
    }
    let mut header = Header::new(Algorithm::RS256);
    header.kid = Some("test-kid".to_owned());
    encode(&header, &claims, &EncodingKey::from_rsa_pem(TEST_KEY).unwrap()).unwrap()
}

fn record(id: &str, revision: i64, kind: &str, body: Value) -> Value {
    json!({ "id": id, "revision": revision, "kind": kind, "body": body, "deleted_at": null,
        "created_at": "2026-12-30T07:00:00Z", "changed_at": "2026-12-30T07:00:00Z" })
}

fn dream(id: &str, revision: i64, title: &str, original: &str) -> Value {
    let body = json!({ "kind": "dream", "recall": "clear", "day": "2026-12-30", "day_certain": true,
        "title": title, "original": original });
    record(id, revision, "dream", body)
}

#[sqlx::test]
async fn only_people_on_the_list_get_in(db: PgPool) {
    let app = TestApp::new(db.clone());
    let sign_in = |token: String| app.call(Method::POST, "/v1/auth/google", "", json!({ "id_token": token }));

    let (status, first) = sign_in(id_token("ola@example.com", json!({}))).await;
    assert_eq!(status, StatusCode::OK, "{first}");
    let token = first["session"]["token"].as_str().unwrap();
    assert_eq!(app.get("/v1/me", token).await["email"], "ola@example.com");

    assert_eq!(sign_in(id_token("stranger@example.com", json!({}))).await.0, StatusCode::FORBIDDEN);
    let users: i64 = sqlx::query_scalar("SELECT count(*) FROM users").fetch_one(&db).await.unwrap();
    assert_eq!(users, 1, "a stranger leaves no trace");
    for bad in
        [json!({ "aud": "other" }), json!({ "exp": 1000 }), json!({ "email_verified": false }), json!({ "iss": "x" })]
    {
        let (status, _) = sign_in(id_token("ola@example.com", bad.clone())).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED, "{bad}");
    }
    // Another Google account with the address of a user who has signed in.
    let (status, _) = sign_in(id_token("ola@example.com", json!({ "sub": "someone-else" }))).await;
    assert_eq!(status, StatusCode::CONFLICT);

    // Taken off the list: the session ends too. With an empty list nobody has access.
    for list in ["jan@example.com", ""] {
        let without = TestApp { router: dreams_api::app(state(db.clone(), list)), db: db.clone() };
        assert_eq!(without.call(Method::GET, "/v1/sync", token, Value::Null).await.0, StatusCode::UNAUTHORIZED);
    }

    assert_eq!(app.call(Method::POST, "/v1/auth/sign-out", token, Value::Null).await.0, StatusCode::NO_CONTENT);
    assert_eq!(app.call(Method::GET, "/v1/me", token, Value::Null).await.0, StatusCode::UNAUTHORIZED);
}

#[sqlx::test]
async fn nothing_private_without_signing_in(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    for (method, path) in [
        (Method::GET, "/v1/me"),
        (Method::GET, "/v1/sync"),
        (Method::POST, "/v1/sync"),
        (Method::GET, "/v1/dream-proposals"),
        (Method::GET, "/v1/dream-proposals/report"),
        (Method::POST, "/v1/dream-proposals/decisions"),
        (Method::GET, "/v1/reports"),
        (Method::GET, "/v1/reports/options"),
        (Method::GET, "/v1/reports/DREAMS-1/comments"),
        (Method::POST, "/v1/reports"),
        (Method::POST, "/v1/auth/sign-out"),
        (Method::GET, "/v1/me/connections"),
        (Method::DELETE, "/v1/me/connections/00000000-0000-4000-8000-000000000001"),
        (Method::GET, "/mcp"),
        (Method::POST, "/mcp"),
    ] {
        for token in ["", "dreams_wrong"] {
            let (status, body) = app.call(method.clone(), path, token, json!({})).await;
            assert_eq!(status, StatusCode::UNAUTHORIZED, "{method} {path}");
            assert!(!body.to_string().contains("las"));
        }
    }
    sqlx::query("UPDATE sessions SET expires_at = now() - interval '1 second'").execute(&app.db).await.unwrap();
    assert_eq!(app.call(Method::GET, "/v1/sync", &ola, Value::Null).await.0, StatusCode::UNAUTHORIZED);
}

#[sqlx::test]
async fn journals_are_apart(db: PgPool) {
    let app = TestApp::new(db);
    let (ola, jan) = (app.sign_in("ola@example.com").await, app.sign_in("jan@example.com").await);
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    assert_eq!(app.get("/v1/sync", &jan).await["records"], json!([]));

    // The same id in another account is another record, and a chat can't reach over either.
    let answer = app.push(&jan, json!([dream(DREAM, 1, "Moje", "Mój sen")])).await;
    assert_eq!(answer["conflicts"], json!([]));
    assert_eq!(app.get("/v1/sync", &ola).await["records"][0]["body"]["title"], "Las");
    app.push(&ola, json!([dream(OTHER, 0, "Rzeka", "Płynę.")])).await;
    let (chat, _) = app.connect("jan@example.com").await;
    assert_eq!(app.tool(&chat, "journal_overview", json!({})).await.unwrap()["dreams"], 1);
    let proposal = json!({ "proposals": [{ "dream_id": OTHER, "type": "interpretation", "text": "x" }] });
    assert!(app.tool(&chat, "propose_additions", proposal).await.unwrap_err().contains("there is no dream"));
}

#[sqlx::test]
async fn changes_go_both_ways(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let sent = json!([dream(DREAM, 0, "Las", "Idę przez las."), dream(OTHER, 0, "Rzeka", "Płynę.")]);
    let first = app.push(&ola, sent.clone()).await;
    assert_eq!(first["accepted"], json!([{ "id": DREAM, "revision": 1 }, { "id": OTHER, "revision": 2 }]));
    // The answer got lost and the phone sends the same again.
    assert_eq!(app.push(&ola, sent).await, first);

    app.push(&ola, json!([dream(DREAM, 1, "Ciemny las", "Idę przez las.")])).await;
    let new = app.get("/v1/sync?since=2", &ola).await;
    assert_eq!((new["records"].as_array().unwrap().len(), &new["more"]), (1, &json!(false)));
    assert_eq!(
        (&new["records"][0]["revision"], &new["records"][0]["body"]["title"]),
        (&json!(3), &json!("Ciemny las"))
    );

    // A deleted record stays as a trace, without what was written in it.
    let mut gone = dream(OTHER, 2, "Rzeka", "Płynę.");
    gone["deleted_at"] = json!("2026-12-30T08:00:00Z");
    app.push(&ola, json!([gone])).await;
    let trace = &app.get("/v1/sync?since=3", &ola).await["records"][0];
    assert!(trace["body"].is_null() && trace["deleted_at"].is_string());
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM records WHERE body::text LIKE '%Płynę%'")
        .fetch_one(&app.db)
        .await
        .unwrap();
    assert_eq!(left, 0);
}

#[sqlx::test]
async fn a_conflict_changes_nothing_and_says_what_is_there(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    app.push(&ola, json!([dream(DREAM, 1, "Z telefonu", "Idę przez las.")])).await;
    let answer =
        app.push(&ola, json!([dream(DREAM, 1, "Z tabletu", "Idę przez las."), dream(OTHER, 0, "", "x")])).await;
    assert_eq!(answer["conflicts"][0]["body"]["title"], "Z telefonu");
    assert_eq!(answer["accepted"][0]["id"], OTHER, "the rest is saved");

    // The original stays also when the version is right.
    let answer = app.push(&ola, json!([dream(DREAM, 2, "Las", "Coś innego.")])).await;
    assert_eq!(answer["conflicts"][0]["body"]["original"], "Idę przez las.");
}

#[sqlx::test]
async fn broken_records_are_refused_whole(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let good = dream(DREAM, 0, "Las", "Idę przez las.");
    for bad in [
        record(OTHER, 0, "dream", json!({ "kind": "dream" })),
        record(OTHER, 0, "nonsense", json!({})),
        record("not-an-id", 0, "check_in", json!({ "day": "2026-12-30", "mood": null })),
        record(OTHER, 0, "check_in", json!({ "day": "2026-13-30", "mood": null })),
        dream(OTHER, 0, "", "a\0b"),
        dream(OTHER, 0, "", &"x".repeat(200_001)),
    ] {
        let (status, _) = app.call(Method::POST, "/v1/sync", &ola, json!({ "records": [good, bad] })).await;
        assert!(status.is_client_error(), "{status}");
    }
    assert_eq!(app.get("/v1/sync", &ola).await["records"], json!([]));
}

#[sqlx::test]
async fn long_journals_come_in_parts(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let ids: Vec<String> = (0..600).map(|n| format!("00000000-0000-4000-9000-{n:012}")).collect();
    for part in ids.chunks(300) {
        app.push(&ola, part.iter().map(|id| dream(id, 0, "", "x")).collect()).await;
    }
    let first = app.get("/v1/sync", &ola).await;
    assert_eq!((first["records"].as_array().unwrap().len(), &first["more"]), (500, &json!(true)));
    let rest = app.get("/v1/sync?since=500", &ola).await;
    assert_eq!((rest["records"].as_array().unwrap().len(), &rest["more"]), (100, &json!(false)));
    let (status, _) = app
        .call(
            Method::POST,
            "/v1/sync",
            &ola,
            json!({ "records": ids[..501].iter().map(|id| dream(id, 0, "", "x")).collect::<Vec<_>>() }),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[sqlx::test]
async fn a_chat_only_proposes(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let water = "00000000-0000-4000-8000-0000000000aa";
    app.push(&ola, json!([
        dream(DREAM, 0, "Las", "Idę przez las."),
        record(OTHER, 0, "dream", json!({ "kind": "not_remembered", "recall": null, "day": "2026-11-02", "day_certain": true, "title": null, "original": "" })),
        record(water, 0, "element", json!({ "kind": "symbol", "name": "Woda" })),
    ])).await;
    let (chat, _) = app.connect("ola@example.com").await;

    let proposals = json!({ "proposals": [
        { "dream_id": DREAM, "type": "interpretation", "text": "Może chodzi o drogę." },
        { "dream_id": DREAM, "type": "feeling", "phase": "during", "name": " Spokój ", "intensity": "light" },
        { "dream_id": DREAM, "type": "element", "kind": "symbol", "name": "woda" },
        { "dream_id": DREAM, "type": "element", "kind": "place", "name": "las" },
    ] });
    assert_eq!(
        app.tool(&chat, "propose_additions", proposals.clone()).await.unwrap(),
        json!({ "proposed": 4, "already_there": 0 })
    );
    assert_eq!(
        app.tool(&chat, "propose_additions", proposals).await.unwrap(),
        json!({ "proposed": 0, "already_there": 4 })
    );

    // The phone gets them as records like any others, marked.
    let new = app.get("/v1/sync?since=3", &ola).await;
    let new = new["records"].as_array().unwrap();
    let kinds: Vec<_> = new.iter().map(|r| r["kind"].as_str().unwrap()).collect();
    assert_eq!(kinds, ["note", "feeling", "occurrence", "element", "occurrence"]);
    assert!(new.iter().filter(|r| r["kind"] != "element").all(|r| r["body"]["proposed"] == true));
    assert_eq!((&new[0]["body"]["origin"], &new[1]["body"]["name"]), (&json!("agent"), &json!("spokój")));
    assert_eq!(new[2]["body"]["element_id"], water, "the symbol that was there is used");

    for (dream, what) in [
        (OTHER, json!({ "type": "interpretation", "text": "x" })),
        (water, json!({ "type": "interpretation", "text": "x" })),
        (DREAM, json!({ "type": "interpretation", "text": "  " })),
        (DREAM, json!({ "type": "feeling", "phase": "awake", "name": "x" })),
        (DREAM, json!({ "type": "original", "text": "x" })),
    ] {
        let mut bad = what.clone();
        bad["dream_id"] = json!(dream);
        let good = json!({ "dream_id": DREAM, "type": "edited", "text": "Dobre" });
        let answer = app.tool(&chat, "propose_additions", json!({ "proposals": [good, bad] })).await;
        assert!(answer.is_err(), "{what}");
    }
    let journal = app.journal(&ola).await;
    assert_eq!(journal["notes"].as_array().unwrap().len(), 1, "a refused set adds nothing");
}

/// An entry of an import: a dream with all that can belong to it.
fn full(external_id: &str, original: &str) -> Value {
    json!({
        "source": "Zeszyt 2019", "external_id": external_id, "kind": "dream", "day": "2019-03-02", "day_certain": false,
        "title": " Las ", "recall": "fragment", "original": original,
        "notes": [
            { "kind": "edited", "text": "Szedłem przez las." },
            { "kind": "interpretation", "origin": "archive", "day": "2019-03-04", "text": "Droga" },
            { "kind": "interpretation", "origin": "own", "text": "Wybór" },
            { "kind": "interpretation", "origin": "agent", "text": "Może niepewność" },
            { "kind": "association", "text": "Dom babci" },
            { "kind": "reflection", "text": "Wrócić do tego" },
        ],
        "feelings": [{ "phase": "during", "name": " Lęk ", "intensity": "clear" }, { "phase": "after", "name": "ulga" }],
        "elements": [
            { "kind": "symbol", "name": "woda" }, { "kind": "archetype", "name": "Cień" },
            { "kind": "person", "name": "Babcia" }, { "kind": "place", "name": "las" }, { "kind": "place", "name": "Las" },
        ],
    })
}

#[sqlx::test]
async fn proposed_dreams_wait_apart_until_the_user_decides(db: PgPool) {
    let app = TestApp::new(db.clone());
    let ola = app.sign_in("ola@example.com").await;
    let water = "00000000-0000-4000-8000-0000000000aa";
    app.push(
        &ola,
        json!([
            dream(DREAM, 0, "Rzeka", "Płynę."),
            record(water, 0, "element", json!({ "kind": "symbol", "name": "Woda" }))
        ]),
    )
    .await;
    let (chat, _) = app.connect("ola@example.com").await;
    let before = app.get("/v1/sync", &ola).await;

    let night = json!({ "source": "Zeszyt 2019", "external_id": "2", "kind": "not_remembered", "day": "2019-03-03", "day_certain": true });
    let import = json!({ "dreams": [full("1", "  Idę  przez las.\n"), night, full("3", "Coś zupełnie innego.")] });
    let mut dry = import.clone();
    dry["dry_run"] = json!(true);
    let checked = app.tool(&chat, "propose_dreams", dry).await.unwrap();
    assert_eq!((&checked["summary"]["proposed"], &checked["results"][0]["id"]), (&json!(3), &Value::Null));
    assert_eq!(checked["results"][0]["preview"]["title"], "Las");
    assert_eq!(app.get("/v1/dream-proposals", &ola).await["items"], json!([]), "a dry run saves nothing");

    let answer = app.tool(&chat, "propose_dreams", import.clone()).await.unwrap();
    assert_eq!(
        answer["summary"],
        json!({ "received": 3, "proposed": 3, "already_there": 0, "invalid": 0, "with_possible_duplicates": 0 })
    );
    let again = app.tool(&chat, "propose_dreams", import.clone()).await.unwrap();
    assert_eq!((&again["summary"]["already_there"], &again["results"][0]["same_content"]), (&json!(3), &json!(true)));
    let mut changed = full("1", "Podmieniony tekst");
    changed["title"] = Value::Null;
    let other = app.tool(&chat, "propose_dreams", json!({ "dreams": [changed] })).await.unwrap();
    assert_eq!(
        (&other["results"][0]["outcome"], &other["results"][0]["same_content"]),
        (&json!("already_there"), &json!(false))
    );

    // Nothing of it is in the journal, for the phone or for the chat.
    assert_eq!(app.get("/v1/sync", &ola).await, before);
    assert_eq!(app.journal(&ola).await["dreams"].as_array().unwrap().len(), 1);
    let queue = app.get("/v1/dream-proposals", &ola).await;
    let ids: Vec<&str> = queue["items"].as_array().unwrap().iter().map(|i| i["id"].as_str().unwrap()).collect();
    assert_eq!(queue["items"][0]["entry"]["original"], "  Idę  przez las.\n", "to the letter");
    assert_eq!(
        queue["items"][0]["entry"]["elements"].as_array().unwrap().len(),
        4,
        "the same place named twice is one"
    );

    let decision = json!({
        "accept": [{ "id": ids[0], "without": { "notes": [3], "elements": [2] } }, { "id": ids[1] }], "reject": [ids[2]],
    });
    assert_eq!(
        app.call(Method::POST, "/v1/dream-proposals/decisions", &chat, decision.clone()).await.0,
        StatusCode::UNAUTHORIZED
    );
    let decided = app.post("/v1/dream-proposals/decisions", &ola, decision.clone()).await;
    assert_eq!((decided["accepted"].as_array().unwrap().len(), &decided["rejected"]), (2, &json!([ids[2]])));
    assert_eq!(app.post("/v1/dream-proposals/decisions", &ola, decision).await, decided, "asked twice, done once");
    let turned = app
        .post("/v1/dream-proposals/decisions", &ola, json!({ "accept": [{ "id": ids[2] }], "reject": [ids[0]] }))
        .await;
    assert_eq!(turned["decided_before"], json!([ids[2], ids[0]]));

    let id = &decided["accepted"][0]["dream_id"];
    let journal = app.journal(&ola).await;
    let of = |kind: &str| -> Vec<Value> {
        journal[kind].as_array().unwrap().iter().filter(|r| r["dream_id"] == *id).cloned().collect()
    };
    let dream = journal["dreams"].as_array().unwrap().iter().find(|d| d["id"] == *id).unwrap();
    assert_eq!(
        *dream,
        json!({ "id": id, "kind": "dream", "day": "2019-03-02", "day_certain": false, "title": "Las", "recall": "fragment", "original": "  Idę  przez las.\n" })
    );
    let notes: Vec<_> = of("notes").iter().map(|n| (n["kind"].clone(), n["origin"].clone())).collect();
    assert_eq!(
        json!(notes),
        json!([
            ["edited", "agent"],
            ["interpretation", "archive"],
            ["interpretation", "own"],
            ["association", null],
            ["reflection", null]
        ])
    );
    assert_eq!(of("notes")[1]["day"], "2019-03-04");
    assert_eq!((of("feelings").len(), &of("feelings")[0]["name"]), (2, &json!("lęk")));
    assert_eq!((of("occurrences").len(), &of("occurrences")[0]["element_id"]), (3, &json!(water)));
    assert!(["notes", "feelings", "occurrences"].iter().all(|k| of(k).iter().all(|r| r["proposed"] == false)));
    assert!(!journal["elements"].to_string().contains("Babcia"));
    assert_eq!(journal["dreams"][0]["original"], "Płynę.", "what was there stays");

    // The phone reads the new records after those it has, and what was decided leaves only a trace.
    assert_eq!(app.get("/v1/sync?since=2", &ola).await["records"].as_array().unwrap().len(), 1 + 5 + 2 + 2 + 3 + 1);
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM dream_proposals WHERE entry IS NOT NULL")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(left, 0);
    let once_more = app.tool(&chat, "propose_dreams", import).await.unwrap();
    let statuses: Vec<_> = once_more["results"].as_array().unwrap().iter().map(|r| r["status"].clone()).collect();
    assert_eq!(json!(statuses), json!(["accepted", "accepted", "rejected"]), "nothing comes back");
    assert_eq!(
        app.get("/v1/dream-proposals/report", &ola).await["sources"]["Zeszyt 2019"],
        json!({ "waiting": 0, "accepted": 2, "rejected": 1 })
    );
    assert_eq!(app.get("/v1/dream-proposals?status=accepted", &ola).await["items"][0]["dream_id"], *id);
}

#[sqlx::test]
async fn an_import_tells_what_is_wrong_and_what_looks_the_same(db: PgPool) {
    let app = TestApp::new(db);
    let (ola, jan) = (app.sign_in("ola@example.com").await, app.sign_in("jan@example.com").await);
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    let (chat, _) = app.connect("ola@example.com").await;

    let with = |changes: Value| {
        let mut entry = full("x", "Tekst");
        for (field, value) in changes.as_object().unwrap() {
            entry[field] = value.clone();
        }
        entry
    };
    let mut nameless = full("x", "Tekst");
    nameless.as_object_mut().unwrap().remove("day_certain");
    let bad = [
        nameless,
        json!("tekst"),
        with(json!({ "external_id": " " })),
        with(json!({ "source": 5 })),
        with(json!({ "day": "2019-02-30" })),
        with(json!({ "day": "2100-01-01" })),
        with(json!({ "original": " " })),
        with(json!({ "original": "a\u{0}b" })),
        with(json!({ "orginal": "literówka" })),
        with(json!({ "proposed": false })),
        with(json!({ "kind": "not_remembered" })),
        with(json!({ "notes": [{ "kind": "interpretation", "text": "x" }] })),
        with(json!({ "notes": [{ "kind": "meaning", "text": "x" }] })),
        with(json!({ "notes": [{ "kind": "reflection", "text": " " }] })),
        with(json!({ "feelings": [{ "phase": "awake", "name": "x" }] })),
        with(json!({ "elements": [{ "kind": "animal", "name": "x" }] })),
    ];
    let mut dreams = bad.to_vec();
    dreams.extend([
        full("1", "Idę przez las!"),
        full("2", "Inny sen"),
        full("2", "Jeszcze inny"),
        full("3", "inny sen."),
    ]);
    let answer = app.tool(&chat, "propose_dreams", json!({ "dreams": dreams })).await.unwrap();
    let results = answer["results"].as_array().unwrap();
    for (sent, result) in bad.iter().zip(results) {
        assert_eq!(
            (&result["outcome"], result["errors"].as_array().unwrap().is_empty()),
            (&json!("invalid"), false),
            "{sent}"
        );
    }
    assert_eq!(
        answer["summary"],
        json!({ "received": 20, "proposed": 3, "already_there": 0, "invalid": 17, "with_possible_duplicates": 2 })
    );
    let same = |i: usize| &results[i]["possible_duplicates"][0];
    assert_eq!(
        (&same(16)["place"], &same(16)["id"], &same(16)["reason"]),
        (&json!("journal"), &json!(DREAM), &json!("same_text"))
    );
    assert_eq!((&same(19)["place"], &same(19)["external_id"]), (&json!("request"), &json!("2")));
    assert_eq!(results[18]["errors"], json!(["external_id: it is twice in this request"]));

    let page = app.get("/v1/dream-proposals?limit=2", &ola).await;
    assert_eq!((page["items"].as_array().unwrap().len(), &page["more"]), (2, &json!(true)));
    assert_eq!(page["items"][1]["possible_duplicates"][0]["place"], "queue");
    let after = page["items"][1]["id"].as_str().unwrap();
    let rest = app.get(&format!("/v1/dream-proposals?limit=2&after={after}"), &ola).await;
    assert_eq!((rest["items"][0]["external_id"].as_str(), &rest["more"]), (Some("3"), &json!(false)));

    // Another user sees none of it and decides nothing about it.
    assert_eq!(app.get("/v1/dream-proposals", &jan).await["items"], json!([]));
    let foreign = json!({ "accept": [{ "id": after }] });
    assert_eq!(app.call(Method::POST, "/v1/dream-proposals/decisions", &jan, foreign).await.0, StatusCode::NOT_FOUND);
    let many = json!({ "dreams": vec![full("y", "x"); 101] });
    assert!(app.tool(&chat, "propose_dreams", many).await.is_err());
}

/// Stands in for PMO, recording what it receives as (method and path, body).
#[derive(Clone, Default)]
struct FakePmo {
    calls: Arc<Mutex<Vec<(String, String)>>>,
    /// Answers everything but the project with this status.
    failing: Arc<Mutex<Option<StatusCode>>>,
}

impl FakePmo {
    async fn start(&self) -> Pmo {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        let router = Router::new().fallback(Self::answer).layer(DefaultBodyLimit::disable()).with_state(self.clone());
        tokio::spawn(async move { axum::serve(listener, router).await });
        Pmo::new(url, "pmo_a_test".to_owned(), "DREAMS".to_owned()).unwrap()
    }

    async fn answer(State(pmo): State<Self>, request: AxumRequest) -> Response {
        assert_eq!(request.headers()[header::AUTHORIZATION], "Bearer pmo_a_test");
        assert!(!request.headers().contains_key(header::ORIGIN));
        let call = format!("{} {}", request.method(), request.uri());
        let Ok(body) = request.into_body().collect().await else {
            pmo.calls.lock().unwrap().push((call, "broken off".to_owned()));
            return StatusCode::BAD_REQUEST.into_response();
        };
        let body = String::from_utf8_lossy(&body.to_bytes()).into_owned();
        pmo.calls.lock().unwrap().push((call.clone(), body.clone()));
        if call == "GET /v1/projects/DREAMS" {
            let project = json!({
                "key": "DREAMS", "name": "Dreams",
                "issue_types": [{ "id": "bug", "label": "Błąd" }, { "id": "idea", "label": "Pomysł" }],
                "platforms": [{ "id": "web", "label": "Web" }, { "id": "android", "label": "Android" }],
            });
            return Json(project).into_response();
        }
        if let Some(status) = *pmo.failing.lock().unwrap() {
            return (status, Json(json!({ "error": "x", "message": "PMO says no" }))).into_response();
        }
        let issue = |number: i32, issue_type: &str| {
            json!({
                "key": format!("DREAMS-{number}"), "type": issue_type, "status": "brand_new_status", "priority": "P3",
                "title": "Title", "description": null, "platform": "web", "private": false, "comment_count": 1,
                "reporter": { "id": "x", "name": "Jan Sekret", "email": "jan@example.com" },
                "created_at": "2026-12-01T10:00:00Z", "updated_at": "2026-12-01T10:00:00Z",
            })
        };
        if call.starts_with("GET /v1/projects/DREAMS/issues") {
            let items = [issue(3, "bug"), issue(2, "todo"), issue(1, "idea")];
            return Json(json!({ "items": items, "next_offset": 3 })).into_response();
        }
        if call.ends_with("/comments") {
            let comment = json!({
                "id": "0193f0a0-0000-7000-8000-000000000000", "body": "Już wkrótce", "internal": false,
                "author": { "kind": "user", "name": "Mat" }, "created_at": "2026-12-02T10:00:00Z",
            });
            return Json(json!([comment])).into_response();
        }
        if call.ends_with("/attachments") && body.contains("not really an image") {
            let error = json!({ "error": "unsupported", "message": "not an image" });
            return (StatusCode::UNSUPPORTED_MEDIA_TYPE, Json(error)).into_response();
        }
        (StatusCode::CREATED, Json(issue(12, "idea"))).into_response()
    }

    fn take_calls(&self) -> Vec<(String, String)> {
        std::mem::take(&mut self.calls.lock().unwrap())
    }
}

impl TestApp {
    /// Sends the report form: texts as (name, value), files as (name, content type, content).
    async fn report(&self, token: &str, texts: &[(&str, &str)], files: &[(&str, &str, &str)]) -> (StatusCode, Value) {
        let mut body = String::new();
        for (name, value) in texts {
            body += &format!("--XX\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n{value}\r\n");
        }
        for (name, content_type, content) in files {
            body += &format!(
                "--XX\r\nContent-Disposition: form-data; name=\"files\"; filename=\"{name}\"\r\n\
                 Content-Type: {content_type}\r\n\r\n{content}\r\n"
            );
        }
        body += "--XX--\r\n";
        let request = Request::post("/v1/reports")
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "multipart/form-data; boundary=XX")
            .body(Body::from(body))
            .unwrap();
        let response = self.router.clone().oneshot(request).await.unwrap();
        let status = response.status();
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap_or(Value::Null))
    }
}

#[sqlx::test]
async fn reports_are_read_from_pmo(db: PgPool) {
    let pmo = FakePmo::default();
    let app = TestApp::with_pmo(db, Some(pmo.start().await));
    let ola = app.sign_in("ola@example.com").await;

    let options = app.get("/v1/reports/options", &ola).await;
    assert_eq!(options["issue_types"][1], json!({ "id": "idea", "label": "Pomysł" }));
    assert_eq!(options["platforms"][1]["id"], "android");

    pmo.take_calls();
    let page = app.get("/v1/reports?status=open&limit=5&offset=10", &ola).await;
    let keys: Vec<_> = page["items"].as_array().unwrap().iter().map(|r| r["key"].as_str().unwrap()).collect();
    assert_eq!(keys, ["DREAMS-3", "DREAMS-1"], "the admins' to-dos are left out");
    assert_eq!((&page["next_offset"], &page["items"][0]["status"]), (&json!(3), &json!("brand_new_status")));
    assert!(!page.to_string().contains("Sekret") && !page.to_string().contains("jan@"), "{page}");
    app.get("/v1/reports?q=mapa%20%26%20plan", &ola).await;
    let calls: Vec<String> = pmo.take_calls().into_iter().map(|(call, _)| call).collect();
    assert_eq!(
        calls,
        [
            "GET /v1/projects/DREAMS/issues?limit=5&offset=10&status=open",
            "GET /v1/projects/DREAMS/issues?limit=20&offset=0&q=mapa+%26+plan&milestone=all",
        ]
    );

    let comments = app.get("/v1/reports/dreams-3/comments", &ola).await;
    assert_eq!((&comments[0]["author"], &comments[0]["body"]), (&json!("Mat"), &json!("Już wkrótce")));
    pmo.take_calls();
    for key in ["DM-3", "DREAMS-x", "DREAMS", "DREAMS-3%2F..%2F4"] {
        let (status, _) = app.call(Method::GET, &format!("/v1/reports/{key}/comments"), &ola, Value::Null).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{key}");
    }
    assert!(pmo.take_calls().is_empty(), "PMO is not asked about other projects");
}

#[sqlx::test]
async fn reports_are_sent_as_the_signed_in_user(db: PgPool) {
    let pmo = FakePmo::default();
    let app = TestApp::with_pmo(db, Some(pmo.start().await));
    let (_, signed_in) = app
        .call(Method::POST, "/v1/auth/google", "", json!({ "id_token": id_token("ola@example.com", json!({})) }))
        .await;
    let ola = signed_in["session"]["token"].as_str().unwrap();

    let texts = [
        ("type", "idea"),
        ("title", " Tryb ciemny "),
        ("description", ""),
        ("platform", "android"),
        ("reporter", "{\"email\":\"jan@example.com\"}"),
        ("email", "jan@example.com"),
    ];
    let files = [
        ("a.png", "image/png", "first image"),
        ("b.png", "image/png", "not really an image"),
        ("c.pdf", "application/pdf", "a document"),
        ("d.mp4", "video/mp4", "one too many"),
    ];
    let (status, created) = app.report(ola, &texts, &files).await;
    assert_eq!(status, StatusCode::CREATED, "{created}");
    assert_eq!((&created["key"], &created["failed_files"]), (&json!("DREAMS-12"), &json!(["b.png", "c.pdf", "d.mp4"])));
    assert!(created.get("reporter").is_none() && !created.to_string().contains("Sekret"));

    let calls = pmo.take_calls();
    let paths: Vec<&str> = calls.iter().map(|(call, _)| call.as_str()).collect();
    assert_eq!(
        paths,
        [
            "GET /v1/projects/DREAMS",
            "POST /v1/projects/DREAMS/issues",
            "POST /v1/issues/DREAMS-12/attachments",
            "POST /v1/issues/DREAMS-12/attachments",
        ]
    );
    assert_eq!(
        serde_json::from_str::<Value>(&calls[1].1).unwrap(),
        json!({
            "type": "idea", "title": "Tryb ciemny", "description": null, "platform": "android",
            "reporter": { "email": "ola@example.com", "name": "Ola" },
        })
    );
    assert!(calls[2].1.contains("name=\"file\"") && calls[2].1.contains("a.png") && calls[2].1.contains("first image"));

    // A file over the limit is broken off, and the report stays.
    let big = "x".repeat(50 * 1024 * 1024 + 1);
    let (status, created) = app.report(ola, &texts[..2], &[("big.png", "image/png", &big)]).await;
    assert_eq!((status, &created["failed_files"]), (StatusCode::CREATED, &json!(["big.png"])));

    pmo.take_calls();
    let long = "x".repeat(5001);
    for bad in [
        vec![("type", "todo"), ("title", "Tytuł")],
        vec![("title", "Tytuł")],
        vec![("type", "bug"), ("title", " ab ")],
        vec![("type", "bug"), ("title", "Tytuł"), ("platform", "ios")],
        vec![("type", "bug"), ("title", "Tytuł"), ("description", &long)],
    ] {
        let (status, body) = app.report(ola, &bad, &[("a.png", "image/png", "image")]).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    }
    assert!(pmo.take_calls().is_empty(), "nothing invalid reaches PMO");

    // Their chat reports in their name too.
    let (chat, _) = app.connect("ola@example.com").await;
    let report = json!({ "type": "idea", "title": "Tryb ciemny", "platform": "android" });
    app.tool(&chat, "report_idea_or_bug", report).await.unwrap();
    assert!(pmo.take_calls()[0].1.contains("ola@example.com"));
}

/// Sends one file as a form, the way curl or, with `accept`, a browser does.
async fn send_file(app: &TestApp, path: &str, accept: &str, name: &str, content: &str) -> (StatusCode, String) {
    let body = format!(
        "--XX\r\nContent-Disposition: form-data; name=\"files\"; filename=\"{name}\"\r\n\
         Content-Type: application/octet-stream\r\n\r\n{content}\r\n--XX--\r\n"
    );
    let request = Request::post(path)
        .header(header::ACCEPT, accept)
        .header(header::CONTENT_TYPE, "multipart/form-data; boundary=XX")
        .body(Body::from(body))
        .unwrap();
    let response = app.router.clone().oneshot(request).await.unwrap();
    let status = response.status();
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    (status, String::from_utf8(bytes.to_vec()).unwrap())
}

#[sqlx::test]
async fn a_chat_adds_files_to_a_report(db: PgPool) {
    let pmo = FakePmo::default();
    let app = TestApp::with_pmo(db.clone(), Some(pmo.start().await));
    let (chat, _) = app.connect("ola@example.com").await;

    // ChatGPT finds the field for files by this.
    let (_, answer) = app.mcp(&chat, "tools/list", json!({})).await;
    let tools = answer["result"]["tools"].as_array().unwrap();
    let attach = tools.iter().find(|t| t["name"] == "attach_to_report").unwrap();
    assert_eq!(attach["_meta"]["openai/fileParams"], json!(["files"]));
    assert!(attach["_meta"]["securitySchemes"].is_array());

    // Nothing is fetched from elsewhere, and a chat that gave no file learns what to do.
    pmo.take_calls();
    let files = json!([
        { "download_url": "https://evil.example/a.png", "file_id": "file_1", "file_name": "a.png" },
        "chat_upload",
    ]);
    let told = app.tool(&chat, "attach_to_report", json!({ "key": "dreams-12", "files": files })).await.unwrap();
    assert_eq!((&told["attached"], told["not_attached"].as_array().unwrap().len()), (&json!([]), 2));
    assert!(told["not_attached"][1]["why"].as_str().unwrap().contains("file_upload_address"));
    for files in [json!([]), json!("chat_upload"), Value::Null] {
        let error =
            app.tool(&chat, "attach_to_report", json!({ "key": "DREAMS-12", "files": files })).await.unwrap_err();
        assert!(error.contains("file_upload_address"));
    }
    assert!(!pmo.take_calls().iter().any(|(call, _)| call.starts_with("POST")));

    let told = app.tool(&chat, "file_upload_address", json!({ "key": "dreams-12" })).await.unwrap();
    let path = told["address"].as_str().unwrap().strip_prefix("https://dreams.test").unwrap();
    pmo.take_calls();
    let (status, answer) = send_file(&app, path, "*/*", "a.mp4", "a video").await;
    assert_eq!((status, &*answer), (StatusCode::OK, r#"{"attached":["a.mp4"],"not_attached":[]}"#));
    let calls = pmo.take_calls();
    assert_eq!(calls[0].0, "POST /v1/issues/DREAMS-12/attachments");
    assert!(calls[0].1.contains("a.mp4") && calls[0].1.contains("a video"));
    let (status, answer) = send_file(&app, path, "*/*", "b.png", "not really an image").await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    assert!(answer.contains("not an image"));

    // The same address is a page for the user.
    let request = Request::get(path).header(header::ACCEPT, "text/html").body(Body::empty()).unwrap();
    let response = app.router.clone().oneshot(request).await.unwrap();
    assert_eq!(
        (response.status(), &response.headers()[header::X_FRAME_OPTIONS]),
        (StatusCode::OK, &"DENY".parse().unwrap())
    );
    let (status, answer) = send_file(&app, path, "text/html", "<b>.png", "a picture").await;
    assert_eq!(status, StatusCode::OK);
    assert!(answer.contains("Dodano do zgłoszenia DREAMS-12") && answer.contains("&lt;b&gt;.png"));

    // A changed address opens nothing, nor does a good one of somebody taken off the list.
    pmo.take_calls();
    let (status, _) = send_file(&app, &format!("{path}A"), "*/*", "a.png", "a picture").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let without = AppState { pmo: Some(Arc::new(pmo.start().await)), ..state(db.clone(), "jan@example.com") };
    let without = TestApp { router: dreams_api::app(without), db };
    assert_eq!(send_file(&without, path, "*/*", "a.png", "a picture").await.0, StatusCode::NOT_FOUND);
    assert!(pmo.take_calls().is_empty());
    let other = app.tool(&chat, "file_upload_address", json!({ "key": "GARDEN-1" })).await;
    assert_eq!(other.unwrap_err(), "there is no such report");
}

#[sqlx::test]
async fn reports_fail_softly(db: PgPool) {
    let pmo = FakePmo::default();
    let app = TestApp::with_pmo(db.clone(), Some(pmo.start().await));
    let ola = app.sign_in("ola@example.com").await;
    let valid = [("type", "bug"), ("title", "Plan się nie wczytuje")];

    let (status, _) = app.report("wrong", &valid, &[]).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    for path in ["/v1/reports", "/v1/reports/options", "/v1/reports/DREAMS-1/comments"] {
        assert_eq!(app.call(Method::GET, path, "wrong", Value::Null).await.0, StatusCode::UNAUTHORIZED);
    }
    assert!(pmo.take_calls().is_empty());

    for (answer, status, error) in [
        (StatusCode::BAD_REQUEST, StatusCode::UNPROCESSABLE_ENTITY, "report_rejected"),
        (StatusCode::TOO_MANY_REQUESTS, StatusCode::SERVICE_UNAVAILABLE, "reports_unavailable"),
        (StatusCode::FORBIDDEN, StatusCode::SERVICE_UNAVAILABLE, "reports_unavailable"),
        (StatusCode::INTERNAL_SERVER_ERROR, StatusCode::SERVICE_UNAVAILABLE, "reports_unavailable"),
    ] {
        *pmo.failing.lock().unwrap() = Some(answer);
        let (got, body) = app.report(&ola, &valid, &[]).await;
        assert_eq!((got, body["error"].as_str()), (status, Some(error)), "{answer}: {body}");
    }

    // Without configuration, and with PMO down.
    let down = Pmo::new("http://127.0.0.1:1".to_owned(), "x".to_owned(), "DREAMS".to_owned()).unwrap();
    for app in [TestApp::new(db.clone()), TestApp::with_pmo(db, Some(down))] {
        for path in ["/v1/reports", "/v1/reports/options", "/v1/reports/DREAMS-1/comments"] {
            let (status, body) = app.call(Method::GET, path, &ola, Value::Null).await;
            assert_eq!(status, StatusCode::SERVICE_UNAVAILABLE);
            assert_eq!(body["error"], "reports_unavailable");
        }
        assert_eq!(app.report(&ola, &valid, &[]).await.0, StatusCode::SERVICE_UNAVAILABLE);
    }
}

#[sqlx::test]
async fn open_pages_tell_nothing_private(db: PgPool) {
    let app = TestApp::new(db);
    assert_eq!(app.get("/healthz", "").await, json!({ "status": "ok" }));
    assert_eq!(app.get("/v1/auth/config", "").await, json!({ "google_client_id": CLIENT_ID }));
}

#[tokio::test]
async fn unavailable_without_a_database_and_silent_about_the_reason() {
    let nowhere = PgPoolOptions::new()
        .acquire_timeout(Duration::from_millis(300))
        .connect_lazy("postgres://nobody:secret@127.0.0.1:9/none")
        .unwrap();
    let app = TestApp::new(nowhere);
    let answer = app.call(Method::GET, "/healthz", "", Value::Null).await;
    assert_eq!(answer, (StatusCode::SERVICE_UNAVAILABLE, json!({ "status": "unavailable" })));
}

/// What a browser and a chat do in the sign-in of a chat.
impl TestApp {
    async fn send(&self, method: Method, path: &str, cookie: &str, form: &[(&str, &str)]) -> (Response, String) {
        let body = reqwest::Url::parse_with_params("http://x", form).unwrap().query().unwrap_or_default().to_owned();
        let request = Request::builder()
            .method(method)
            .uri(path)
            .header(header::COOKIE, cookie)
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(Body::from(body))
            .unwrap();
        let (parts, body) = self.router.clone().oneshot(request).await.unwrap().into_parts();
        let text = String::from_utf8(body.collect().await.unwrap().to_bytes().to_vec()).unwrap();
        (Response::from_parts(parts, Body::empty()), text)
    }

    async fn ask(&self, changes: &[(&str, &str)]) -> (Response, String) {
        let mut asked = vec![
            ("client_id", CHAT),
            ("redirect_uri", CHAT_BACK),
            ("response_type", "code"),
            ("code_challenge", CHALLENGE),
            ("code_challenge_method", "S256"),
            ("state", "chat's state"),
            ("scope", "journal"),
            ("resource", "https://dreams.test/mcp"),
        ];
        for (field, value) in changes {
            asked.retain(|(f, _)| f != field);
            asked.push((field, value));
        }
        let url = reqwest::Url::parse_with_params("https://dreams.test/oauth/authorize", asked).unwrap();
        self.send(Method::GET, &format!("/oauth/authorize?{}", url.query().unwrap()), "", &[]).await
    }

    /// Asks and agrees: the browser's cookie, and the state and nonce that Google gets.
    async fn agree(&self) -> (String, String, String) {
        let (response, page) = self.ask(&[]).await;
        assert_eq!(response.status(), StatusCode::OK, "{page}");
        let cookie = response.headers()[header::SET_COOKIE].to_str().unwrap().split(';').next().unwrap().to_owned();
        let request = page.split("name=\"request\" value=\"").nth(1).unwrap().split('"').next().unwrap();
        let (other_browser, _) = self.send(Method::POST, "/oauth/consent", "", &[("request", request)]).await;
        assert_eq!(other_browser.status(), StatusCode::BAD_REQUEST);
        // Agreeing can't be left out.
        let skipped = [("state", request), ("id_token", "x")];
        assert_eq!(
            self.send(Method::POST, "/oauth/google", &cookie, &skipped).await.0.status(),
            StatusCode::BAD_REQUEST
        );
        let (response, _) = self.send(Method::POST, "/oauth/consent", &cookie, &[("request", request)]).await;
        let google = answer(response.headers()[header::LOCATION].to_str().unwrap());
        assert_eq!(google["client_id"], CLIENT_ID);
        assert_eq!(google["redirect_uri"], "https://dreams.test/oauth/google");
        (cookie, google["state"].clone(), google["nonce"].clone())
    }

    async fn google_says(&self, cookie: &str, state: &str, id_token: &str) -> (StatusCode, String) {
        let form = [("state", state), ("id_token", id_token)];
        let (response, page) = self.send(Method::POST, "/oauth/google", cookie, &form).await;
        (response.status(), page)
    }

    async fn code(&self, email: &str) -> String {
        let (cookie, state, nonce) = self.agree().await;
        let (status, page) = self.google_says(&cookie, &state, &id_token(email, json!({ "nonce": nonce }))).await;
        assert_eq!(status, StatusCode::OK, "{page}");
        let url = page.split("content=\"0;url=").nth(1).unwrap().split('"').next().unwrap().replace("&amp;", "&");
        assert!(url.starts_with(CHAT_BACK), "{url}");
        let answer = answer(&url.replace("&#39;", "'"));
        assert_eq!((&*answer["state"], &*answer["iss"]), ("chat's state", "https://dreams.test"));
        answer["code"].clone()
    }

    async fn token(&self, form: &[(&str, &str)]) -> (StatusCode, Value) {
        let (response, body) = self.send(Method::POST, "/oauth/token", "", form).await;
        (response.status(), serde_json::from_str(&body).unwrap())
    }

    async fn redeem(&self, code: &str) -> (StatusCode, Value) {
        self.token(&[
            ("grant_type", "authorization_code"),
            ("client_id", CHAT),
            ("code", code),
            ("redirect_uri", CHAT_BACK),
            ("code_verifier", VERIFIER),
            ("resource", "https://dreams.test/mcp"),
        ])
        .await
    }

    async fn renew(&self, refresh: &str) -> (StatusCode, Value) {
        self.token(&[("grant_type", "refresh_token"), ("client_id", CHAT), ("refresh_token", refresh)]).await
    }

    /// Connects a chat and gives its access and refresh tokens.
    async fn connect(&self, email: &str) -> (String, String) {
        let (status, tokens) = self.redeem(&self.code(email).await).await;
        assert_eq!(status, StatusCode::OK, "{tokens}");
        (tokens["access_token"].as_str().unwrap().to_owned(), tokens["refresh_token"].as_str().unwrap().to_owned())
    }

    async fn mcp(&self, token: &str, method: &str, params: Value) -> (StatusCode, Value) {
        let request = Request::post("/mcp")
            .header(header::HOST, "dreams.test")
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "application/json")
            .header(header::ACCEPT, "application/json, text/event-stream")
            .body(Body::from(json!({ "jsonrpc": "2.0", "id": 1, "method": method, "params": params }).to_string()))
            .unwrap();
        let response = self.router.clone().oneshot(request).await.unwrap();
        let status = response.status();
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap_or(Value::Null))
    }

    /// The answer of a tool, or its error.
    async fn tool(&self, token: &str, name: &str, arguments: Value) -> Result<Value, String> {
        let (status, answer) = self.mcp(token, "tools/call", json!({ "name": name, "arguments": arguments })).await;
        assert_eq!(status, StatusCode::OK, "{answer}");
        let text = answer["result"]["content"][0]["text"].as_str().unwrap_or_else(|| panic!("{answer}"));
        if answer["result"]["isError"] == true { Err(text.to_owned()) } else { Ok(serde_json::from_str(text).unwrap()) }
    }
}

fn answer(url: &str) -> std::collections::HashMap<String, String> {
    reqwest::Url::parse(url).unwrap().query_pairs().into_owned().collect()
}

#[sqlx::test]
async fn a_chat_finds_out_how_to_get_access(db: PgPool) {
    let app = TestApp::new(db);
    let response = app.router.clone().oneshot(Request::post("/mcp").body(Body::empty()).unwrap()).await.unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    let told = response.headers()[header::WWW_AUTHENTICATE].to_str().unwrap();
    assert!(told.contains("resource_metadata=\"https://dreams.test/.well-known/oauth-protected-resource/mcp\""));
    let resource = app.get("/.well-known/oauth-protected-resource/mcp", "").await;
    assert_eq!(resource["resource"], "https://dreams.test/mcp");
    assert_eq!(resource["authorization_servers"], json!(["https://dreams.test"]));
    let server = app.get("/.well-known/oauth-authorization-server", "").await;
    assert_eq!(server["issuer"], "https://dreams.test");
    assert_eq!(server["code_challenge_methods_supported"], json!(["S256"]));
    assert_eq!(server["client_id_metadata_document_supported"], true);
}

#[sqlx::test]
async fn only_a_known_chat_may_ask(db: PgPool) {
    let app = TestApp::new(db);
    let (response, page) = app.ask(&[]).await;
    assert!(page.contains("Chat &lt;Test&gt;") && page.contains("chatgpt.com"), "{page}");
    assert_eq!(response.headers()[header::X_FRAME_OPTIONS], "DENY");
    // Nobody is sent to an address that isn't known.
    for unknown in [("client_id", "https://evil.example/oauth/client.json"), ("redirect_uri", "https://evil.example/")]
    {
        let (response, _) = app.ask(&[unknown]).await;
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
        assert!(!response.headers().contains_key(header::LOCATION));
    }
    for (change, error) in [
        (("code_challenge_method", "plain"), "invalid_request"),
        (("response_type", "token"), "unsupported_response_type"),
        (("resource", "https://other.test/mcp"), "invalid_target"),
    ] {
        let (response, _) = app.ask(&[change]).await;
        let back = answer(response.headers()[header::LOCATION].to_str().unwrap());
        assert_eq!((&*back["error"], &*back["iss"]), (error, "https://dreams.test"));
    }
}

#[sqlx::test]
async fn a_chat_gets_in_only_through_the_users_sign_in(db: PgPool) {
    let app = TestApp::new(db.clone());
    let (cookie, state, nonce) = app.agree().await;
    let right = json!({ "nonce": nonce });
    let token = id_token("ola@example.com", right.clone());
    assert_eq!(app.google_says("", &state, &token).await.0, StatusCode::BAD_REQUEST, "another browser");
    let old = id_token("ola@example.com", json!({}));
    assert_eq!(app.google_says(&cookie, &state, &old).await.0, StatusCode::BAD_REQUEST, "a token for the app");
    let stranger = id_token("stranger@example.com", right);
    assert_eq!(app.google_says(&cookie, &state, &stranger).await.0, StatusCode::FORBIDDEN);
    assert_eq!(app.google_says(&cookie, &format!("{state}A"), &token).await.0, StatusCode::BAD_REQUEST);
    let grants: i64 = sqlx::query_scalar("SELECT count(*) FROM oauth_grants").fetch_one(&db).await.unwrap();
    assert_eq!(grants, 0);

    let code = app.code("ola@example.com").await;
    let form =
        [("grant_type", "authorization_code"), ("client_id", CHAT), ("code", &*code), ("redirect_uri", CHAT_BACK)];
    let wrong = [form.as_slice(), &[("code_verifier", "wrong")]].concat();
    assert_eq!(app.token(&wrong).await.1["error"], "invalid_grant");
    let (status, tokens) = app.redeem(&code).await;
    assert_eq!((status, &tokens["token_type"]), (StatusCode::OK, &json!("Bearer")));
    let access = tokens["access_token"].as_str().unwrap();
    app.tool(access, "journal_overview", json!({})).await.unwrap();
    // A code that comes twice was stolen, so what it gave ends.
    assert_eq!(app.redeem(&code).await.1["error"], "invalid_grant");
    assert_eq!(app.mcp(access, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
}

#[sqlx::test]
async fn a_chats_access_is_renewed_and_ended(db: PgPool) {
    let app = TestApp::new(db.clone());
    let ola = app.sign_in("ola@example.com").await;
    let (access, refresh) = app.connect("ola@example.com").await;

    // It opens only /mcp, and nothing else opens /mcp.
    for path in ["/v1/dream-proposals", "/v1/sync", "/v1/me", "/v1/me/connections"] {
        assert_eq!(app.call(Method::GET, path, &access, Value::Null).await.0, StatusCode::UNAUTHORIZED, "{path}");
    }
    for other in [&ola, &refresh] {
        assert_eq!(app.mcp(other, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
    }

    // Twice at once is fine; much later the same token means that someone else has it.
    let renewed = app.renew(&refresh).await.1["access_token"].as_str().unwrap().to_owned();
    assert_eq!(app.renew(&refresh).await.0, StatusCode::OK);
    app.tool(&renewed, "journal_overview", json!({})).await.unwrap();
    sqlx::query("UPDATE oauth_tokens SET used_at = used_at - interval '2 minutes'").execute(&db).await.unwrap();
    assert_eq!(app.renew(&refresh).await.1["error"], "invalid_grant");
    assert_eq!(app.mcp(&renewed, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);

    let (access, refresh) = app.connect("ola@example.com").await;
    let chats = app.get("/v1/me/connections", &ola).await;
    assert_eq!((chats.as_array().unwrap().len(), &chats[0]["name"]), (1, &json!("Chat <Test>")));
    // Nobody else can end it, and the user can, at once.
    let jan = app.sign_in("jan@example.com").await;
    let path = format!("/v1/me/connections/{}", chats[0]["id"].as_str().unwrap());
    app.call(Method::DELETE, &path, &jan, Value::Null).await;
    app.tool(&access, "journal_overview", json!({})).await.unwrap();
    assert_eq!(app.call(Method::DELETE, &path, &ola, Value::Null).await.0, StatusCode::NO_CONTENT);
    assert_eq!(app.mcp(&access, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(app.renew(&refresh).await.1["error"], "invalid_grant");

    // So does the chat itself, taking the user off the list, and time.
    let (access, refresh) = app.connect("ola@example.com").await;
    app.send(Method::POST, "/oauth/revoke", "", &[("token", &refresh)]).await;
    assert_eq!(app.mcp(&access, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
    let (access, refresh) = app.connect("ola@example.com").await;
    let without = TestApp { router: dreams_api::app(state(db.clone(), "jan@example.com")), db: db.clone() };
    assert_eq!(without.mcp(&access, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(without.renew(&refresh).await.1["error"], "invalid_grant");
    sqlx::query("UPDATE oauth_tokens SET expires_at = now()").execute(&db).await.unwrap();
    assert_eq!(app.mcp(&access, "tools/list", json!({})).await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(app.get("/v1/me/connections", &ola).await, json!([]));
}

#[sqlx::test]
async fn chats_of_both_protocols_see_the_tools(db: PgPool) {
    let app = TestApp::new(db);
    let (access, _) = app.connect("ola@example.com").await;
    let hello =
        json!({ "protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": { "name": "t", "version": "1" } });
    let (_, answer) = app.mcp(&access, "initialize", hello).await;
    assert_eq!(answer["result"]["protocolVersion"], "2025-06-18");
    assert!(answer["result"]["instructions"].as_str().unwrap().contains("Everything you add is a proposal"));
    let (_, answer) = app.mcp(&access, "tools/list", json!({})).await;
    let tools = answer["result"]["tools"].as_array().unwrap();
    let writing: Vec<_> =
        tools.iter().filter(|t| t["annotations"]["readOnlyHint"] != true).map(|t| &t["name"]).collect();
    assert_eq!(
        writing,
        ["propose_additions", "propose_dreams", "report_idea_or_bug", "attach_to_report", "file_upload_address"]
    );

    // Since 2026-07-28 there is no greeting; each request says all.
    let meta = json!({ "io.modelcontextprotocol/protocolVersion": "2026-07-28",
        "io.modelcontextprotocol/clientCapabilities": {}, "io.modelcontextprotocol/clientInfo": { "name": "t", "version": "1" } });
    let request = Request::post("/mcp")
        .header(header::HOST, "dreams.test")
        .header(header::AUTHORIZATION, format!("Bearer {access}"))
        .header(header::CONTENT_TYPE, "application/json")
        .header(header::ACCEPT, "application/json, text/event-stream")
        .header("MCP-Protocol-Version", "2026-07-28")
        .header("Mcp-Method", "tools/call")
        .header("Mcp-Name", "journal_overview")
        .body(Body::from(
            json!({ "jsonrpc": "2.0", "id": 1, "method": "tools/call",
            "params": { "name": "journal_overview", "arguments": {}, "_meta": meta } })
            .to_string(),
        ))
        .unwrap();
    let response = app.router.clone().oneshot(request).await.unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let text = String::from_utf8(response.into_body().collect().await.unwrap().to_bytes().to_vec()).unwrap();
    assert!(text.contains("nights_not_remembered"), "{text}");
}

#[sqlx::test]
async fn a_chat_reads_and_proposes(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let jan = app.sign_in("jan@example.com").await;
    let element = "00000000-0000-4000-8000-000000000011";
    app.push(&jan, json!([dream(DREAM, 0, "Cudzy", "Rzeka Jana.")])).await;
    app.push(
        &ola,
        json!([
            dream(DREAM, 0, "Las", "Idę przez łąkę do rzeki."),
            dream(OTHER, 0, "Dom", &"Długi sen. ".repeat(8000)),
            record(element, 0, "element", json!({ "kind": "symbol", "name": "Rzeka" })),
            record(
                "00000000-0000-4000-8000-000000000012",
                0,
                "occurrence",
                json!({ "dream_id": DREAM, "element_id": element })
            ),
            record(
                "00000000-0000-4000-8000-000000000013",
                0,
                "check_in",
                json!({ "day": "2026-12-30", "mood": "calm" })
            ),
        ]),
    )
    .await;
    let (chat, _) = app.connect("ola@example.com").await;

    let overview = app.tool(&chat, "journal_overview", json!({})).await.unwrap();
    assert_eq!((&overview["dreams"], &overview["elements"][0]["dreams"]), (&json!(2), &json!(1)));
    let found = app.tool(&chat, "search_dreams", json!({ "query": "LAKE rzek", "element": "rzeka" })).await.unwrap();
    assert_eq!((&found["total"], &found["dreams"][0]["id"]), (&json!(1), &json!(DREAM)));
    let none = app.tool(&chat, "search_dreams", json!({ "query": "Jana" })).await.unwrap();
    assert_eq!(none["total"], 0, "another user's dreams are never found");
    let page = app.tool(&chat, "search_dreams", json!({ "limit": 1, "to": "2026-12-30" })).await.unwrap();
    assert_eq!((&page["total"], &page["more"]), (&json!(2), &json!(true)));
    let read = app.tool(&chat, "read_dreams", json!({ "ids": [DREAM, OTHER, element] })).await.unwrap();
    assert_eq!(read["dreams"][0]["original"], "Idę przez łąkę do rzeki.");
    assert_eq!((&read["left_out"], &read["not_found"]), (&json!([OTHER]), &json!([element])));
    let days = app.tool(&chat, "read_waking_days", json!({ "from": "2026-12-30" })).await.unwrap();
    assert_eq!(days["check_ins"][0]["mood"], "calm");

    let added = json!({ "proposals": [{ "dream_id": DREAM, "type": "element", "kind": "place", "name": "Łąka" }] });
    assert_eq!(app.tool(&chat, "propose_additions", added).await.unwrap()["proposed"], 1);
    let overview = app.tool(&chat, "journal_overview", json!({})).await.unwrap();
    assert_eq!(overview["elements"].as_array().unwrap().len(), 1, "a proposal doesn't count yet");
    let read = app.tool(&chat, "read_dreams", json!({ "ids": [DREAM] })).await.unwrap();
    assert_eq!(read["dreams"][0]["elements"][1]["proposed"], true);

    let new = json!({ "dreams": [{ "source": "Rozmowa", "external_id": "2026-12-29/1", "kind": "dream",
        "day": "2026-12-29", "day_certain": true, "original": "Lecę nad miastem." }] });
    assert_eq!(app.tool(&chat, "propose_dreams", new).await.unwrap()["summary"]["proposed"], 1);
    let waiting = app.tool(&chat, "list_proposed_dreams", json!({})).await.unwrap();
    assert_eq!(
        (&waiting["counts"]["total"]["waiting"], &waiting["page"]["items"][0]["source"]),
        (&json!(1), &json!("Rozmowa"))
    );

    // Mistakes are told, and deciding is not there at all.
    assert!(app.tool(&chat, "read_dreams", json!({ "ids": [] })).await.is_err());
    assert!(app.tool(&chat, "read_dreams", json!({ "ids": ["x"] })).await.is_err());
    assert!(app.tool(&chat, "search_reports", json!({})).await.unwrap_err().contains("unavailable"));
    let (_, answer) = app.mcp(&chat, "tools/call", json!({ "name": "decide", "arguments": {} })).await;
    assert!(answer["error"].is_object(), "{answer}");
}

#[sqlx::test]
async fn a_chat_proposes_titles_thoughts_connections_and_summaries(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las."), dream(OTHER, 0, "Rzeka", "Płynę.")])).await;
    let (chat, _) = app.connect("ola@example.com").await;
    let proposals = json!({ "proposals": [
        { "dream_id": DREAM, "type": "title", "text": " Ciemny  las " },
        { "dream_id": DREAM, "type": "association", "text": "Dom babci" },
        { "dream_id": DREAM, "type": "reflection", "text": "Chcę tam wrócić." },
        { "dream_id": DREAM, "type": "interpretation", "text": "Może droga" },
        { "dream_id": DREAM, "type": "interpretation", "origin": "archive", "text": "Zmiana" },
        { "dream_id": DREAM, "type": "link", "other_id": OTHER, "why": "W obu jest droga." },
        { "type": "summary", "month": "2026-12", "text": "Dwa sny o drodze." },
    ] });
    let sent = app.tool(&chat, "propose_additions", proposals.clone()).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 7, "already_there": 0 }));
    let sent = app.tool(&chat, "propose_additions", proposals).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 0, "already_there": 7 }));

    let new = app.get("/v1/sync?since=2&format=2", &ola).await["records"].clone();
    let new: Vec<_> = new.as_array().unwrap().iter().map(|r| &r["body"]).collect();
    assert!(new.iter().all(|b| b["proposed"] == true));
    assert_eq!(new[0]["text"], "Ciemny las");
    assert_eq!((&new[3]["origin"], &new[4]["origin"]), (&json!("agent"), &json!("archive")));
    assert_eq!((&new[5]["other_id"], &new[5]["why"]), (&json!(OTHER), &json!("W obu jest droga.")));
    assert_eq!((&new[6]["day"], &new[6]["dream_id"]), (&json!("2026-12-01"), &Value::Null));
    // An older app would stop at what it doesn't know, or take a proposal for the user's own.
    let old = app.get("/v1/sync?since=2", &ola).await["records"].clone();
    assert_eq!(old.as_array().unwrap().len(), 2, "only the interpretations: {old}");

    // A connection is the user's only once accepted.
    let read = app.tool(&chat, "read_dreams", json!({ "ids": [DREAM] })).await.unwrap();
    assert_eq!(read["dreams"][0]["connected_dreams"], json!([]));

    for bad in [
        json!({ "type": "title", "text": "Bez snu" }),
        json!({ "dream_id": DREAM, "type": "title", "text": "x".repeat(600) }),
        json!({ "dream_id": DREAM, "type": "interpretation", "origin": "own", "text": "x" }),
        json!({ "dream_id": DREAM, "type": "link", "other_id": DREAM, "why": "x" }),
        json!({ "dream_id": DREAM, "type": "link", "other_id": CHAT, "why": "x" }),
        json!({ "dream_id": DREAM, "type": "summary", "month": "2026-12", "text": "x" }),
        json!({ "type": "summary", "month": "2999-01", "text": "x" }),
        json!({ "type": "summary", "month": "grudzień", "text": "x" }),
    ] {
        assert!(app.tool(&chat, "propose_additions", json!({ "proposals": [bad] })).await.is_err(), "{bad}");
    }
}

/// A chat may have an old list of tools, so the answers it starts with say what there is now.
#[sqlx::test]
async fn a_chat_with_an_old_list_learns_what_is_new(db: PgPool) {
    let app = TestApp::new(db);
    app.sign_in("ola@example.com").await;
    let (chat, _) = app.connect("ola@example.com").await;
    let (_, list) = app.mcp(&chat, "tools/list", json!({})).await;
    let list = list["result"]["tools"].as_array().unwrap();
    let propose = list.iter().find(|t| t["name"] == "propose_additions").unwrap();

    let now = app.tool(&chat, "journal_overview", json!({})).await.unwrap()["tools_now"].take();
    assert_eq!(now["tools"], list.iter().map(|t| t["name"].clone()).collect::<Value>());
    let kinds = "edited title association reflection interpretation link summary insight feeling element atlas_entry";
    assert_eq!(now["kinds_of_additions"], kinds.split(' ').collect::<Value>());
    assert_eq!(now["additions"], propose["inputSchema"]["properties"]["proposals"]["items"]["oneOf"]);

    let found = app.tool(&chat, "search_dreams", json!({})).await.unwrap();
    assert_eq!(found["tools_now"]["kinds_of_additions"], now["kinds_of_additions"]);
    assert!(found["tools_now"]["about"].as_str().unwrap().contains("https://chatgpt.com/plugins"));
}

#[sqlx::test]
async fn a_chat_proposes_insights_with_old_dates_and_dreams(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    let (chat, _) = app.connect("ola@example.com").await;
    let proposals = json!({ "proposals": [
        { "type": "insight", "text": " Milczę, gdy się boję. ", "day": "1998-05-02", "day_certain": false, "context": "Po kłótni",
          "dream_ids": [DREAM, DREAM], "interpretation": "Może to dawny sposób na spokój." },
        { "type": "insight", "text": "Lubię początki." },
    ] });
    let sent = app.tool(&chat, "propose_additions", proposals.clone()).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 2, "already_there": 0 }));
    let sent = app.tool(&chat, "propose_additions", proposals).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 0, "already_there": 2 }));

    let new = app.get("/v1/sync?since=1&format=3", &ola).await["records"].clone();
    let kinds: Vec<_> = new.as_array().unwrap().iter().map(|r| r["kind"].as_str().unwrap()).collect();
    assert_eq!(kinds, ["insight", "tie", "note", "insight"]);
    let insight = json!({ "text": "Milczę, gdy się boję.", "context": "Po kłótni", "day": "1998-05-02", "day_certain": false, "origin": "agent", "proposed": true });
    assert_eq!(new[0]["body"], insight);
    assert_eq!(new[1]["body"], json!({ "about_id": new[0]["id"], "other_id": DREAM }));
    // What the chat makes of it is a proposal of its own.
    let note = &new[2]["body"];
    assert_eq!(
        (&note["about_id"], &note["kind"], &note["origin"], &note["proposed"]),
        (&new[0]["id"], &json!("interpretation"), &json!("agent"), &json!(true))
    );
    assert_eq!((&new[3]["body"]["day"], &new[3]["body"]["context"]), (&Value::Null, &json!("")));
    for older in ["/v1/sync?since=1&format=2", "/v1/sync?since=1"] {
        assert_eq!(app.get(older, &ola).await["records"], json!([]), "{older}");
    }

    // The chat reads them by day and with their dreams. Those without a day always come.
    let days = app.tool(&chat, "read_waking_days", json!({ "to": "1998-12-31" })).await.unwrap();
    let old = &days["entries"][0];
    assert_eq!(
        (&old["text"], &old["context"], &old["day"], &old["day_certain"], &old["proposed"], &old["connected"]),
        (
            &insight["text"],
            &insight["context"],
            &insight["day"],
            &json!(false),
            &json!(true),
            &json!([{ "id": DREAM, "type": "dream", "name": "Las" }])
        )
    );
    assert_eq!((&old["notes"][0]["origin"], &old["notes"][0]["proposed"]), (&json!("agent"), &json!(true)));
    assert_eq!(days["entries"][1]["text"], "Lubię początki.");
    let days = app.tool(&chat, "read_waking_days", json!({ "from": "2026-01-01" })).await.unwrap();
    assert_eq!((days["entries"].as_array().unwrap().len(), &days["notes"]), (1, &json!([])));
    let read = app.tool(&chat, "read_dreams", json!({ "ids": [DREAM] })).await.unwrap();
    assert_eq!(read["dreams"][0]["entries"], json!([old]));
    let overview = app.tool(&chat, "journal_overview", json!({})).await.unwrap();
    assert_eq!(overview["insights"], 0, "a proposal doesn't count yet");

    for bad in [
        json!({ "type": "insight", "text": " " }),
        json!({ "type": "insight", "text": "x", "day": "2999-01-01" }),
        json!({ "type": "insight", "text": "x", "dream_ids": [OTHER] }),
        json!({ "type": "insight", "text": "x", "dream_id": DREAM }),
    ] {
        assert!(app.tool(&chat, "propose_additions", json!({ "proposals": [bad] })).await.is_err(), "{bad}");
    }
}

#[sqlx::test]
async fn a_chat_proposes_entries_of_the_atlas(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let water = "00000000-0000-7000-8000-0000000000c1";
    let mut element = dream(water, 0, "", "");
    element["kind"] = json!("element");
    element["body"] = json!({ "kind": "symbol", "name": "woda" });
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las."), element])).await;
    let (chat, _) = app.connect("ola@example.com").await;
    let proposals = json!({ "proposals": [
        { "type": "atlas_entry", "kind": "motif", "name": " Spóźnianie  się ", "meaning": "Nie chcę zawieść.", "associations": ["Dworzec"], "motto": "Zdążę.",
          "hypothesis": "Może chodzi o cudze tempo.", "related": [{ "kind": "symbol", "name": "Woda", "why": "Obie niosą." }], "dream_ids": [DREAM] },
        { "type": "atlas_entry", "kind": "symbol", "name": "woda", "meaning": "Cisza.", "related": [{ "kind": "motif", "name": "spóźnianie się", "why": "Inaczej" }] },
        { "type": "element", "dream_id": DREAM, "kind": "motif", "name": "Spóźnianie się" },
    ] });
    let sent = app.tool(&chat, "propose_additions", proposals.clone()).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 2, "already_there": 1 }));
    let sent = app.tool(&chat, "propose_additions", proposals).await.unwrap();
    assert_eq!(sent, json!({ "proposed": 0, "already_there": 3 }));

    let new = app.get("/v1/sync?since=2&format=4", &ola).await["records"].clone();
    let new = new.as_array().unwrap();
    let motif = &new[0]["id"];
    assert_eq!(new[0]["body"], json!({ "kind": "motif", "name": "Spóźnianie się", "proposed": true }));
    let notes: Vec<_> =
        new[1..5].iter().map(|r| (&r["body"]["kind"], &r["body"]["element_id"], &r["body"]["origin"])).collect();
    let agent = json!("agent");
    for (note, kind) in notes.iter().zip(["meaning", "association", "motto", "interpretation"]) {
        assert_eq!(*note, (&json!(kind), motif, &agent));
    }
    assert_eq!(new[5]["kind"], "element_link");
    assert_eq!(
        new[5]["body"],
        json!({ "element_id": motif, "other_id": water, "why": "Obie niosą.", "proposed": true })
    );
    assert_eq!(new[6]["body"], json!({ "dream_id": DREAM, "element_id": motif, "proposed": true }));
    assert_eq!(
        (new.len(), &new[7]["body"]["element_id"]),
        (8, &json!(water)),
        "the same connection from the other side is known"
    );
    // An app that doesn't know them yet must not stop at them.
    for older in ["/v1/sync?since=2&format=3", "/v1/sync?since=2&format=2", "/v1/sync?since=2"] {
        assert_eq!(app.get(older, &ola).await["records"], json!([]), "{older}");
    }

    // What waits isn't in the dictionary yet.
    let elements = app.tool(&chat, "journal_overview", json!({})).await.unwrap()["elements"].take();
    assert_eq!(elements, json!([{ "kind": "symbol", "name": "woda", "dreams": 0, "meaning": [] }]));
    let accepted: Vec<_> = new
        .iter()
        .map(|r| {
            let mut r = r.clone();
            r["body"]["proposed"] = json!(false);
            r
        })
        .collect();
    app.push(&ola, json!(accepted)).await;
    let elements = app.tool(&chat, "journal_overview", json!({})).await.unwrap()["elements"].take();
    assert_eq!(
        elements[0],
        json!({
            "kind": "motif", "name": "Spóźnianie się", "dreams": 1, "meaning": ["Nie chcę zawieść."], "associations": ["Dworzec"], "motto": "Zdążę.",
            "hypotheses": ["Może chodzi o cudze tempo."], "related": [{ "kind": "symbol", "name": "woda", "why": "Obie niosą." }],
        })
    );
    assert_eq!(elements[1]["related"][0]["name"], "Spóźnianie się");

    for bad in [
        json!({ "type": "atlas_entry", "kind": "motif", "name": " " }),
        json!({ "type": "atlas_entry", "kind": "motif", "name": "x", "dream_id": DREAM }),
        json!({ "type": "atlas_entry", "kind": "motif", "name": "x", "dream_ids": [OTHER] }),
        json!({ "type": "atlas_entry", "kind": "motif", "name": "x", "related": [{ "kind": "motif", "name": "X", "why": "y" }] }),
        json!({ "type": "atlas_entry", "kind": "motif", "name": "x", "related": [{ "kind": "symbol", "name": "y", "why": "" }] }),
    ] {
        assert!(app.tool(&chat, "propose_additions", json!({ "proposals": [bad] })).await.is_err(), "{bad}");
    }
}

#[sqlx::test]
async fn a_new_dream_can_be_changed_before_it_is_accepted(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let (chat, _) = app.connect("ola@example.com").await;
    let mut entry = full("1", "Idę przez las.");
    entry["title_by_agent"] = json!(true);
    app.tool(&chat, "propose_dreams", json!({ "dreams": [entry] })).await.unwrap();
    let waiting = app.get("/v1/dream-proposals", &ola).await["items"][0].clone();
    assert_eq!(waiting["entry"]["title_by_agent"], true);
    let accept = |edited: Value| json!({ "accept": [{ "id": waiting["id"], "without": { "notes": [0, 1] }, "edited": edited }] });
    for bad in [json!({ "notes": { "9": "x" } }), json!({ "elements": { "0": " " } }), json!({ "original": "Inny" })] {
        let (status, _) = app.call(Method::POST, "/v1/dream-proposals/decisions", &ola, accept(bad.clone())).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{bad}");
    }
    // The places are those of the whole entry, and two with one name become one.
    let edited = json!({ "title": "Stary las", "notes": { "2": "Mój wybór" }, "feelings": { "1": "Lęk" }, "elements": { "0": "rzeka" } });
    app.post("/v1/dream-proposals/decisions", &ola, accept(edited)).await;
    let journal = app.journal(&ola).await;
    assert_eq!(
        (&journal["dreams"][0]["title"], &journal["dreams"][0]["original"]),
        (&json!("Stary las"), &json!("Idę przez las."))
    );
    assert_eq!(journal["notes"][0]["text"], "Mój wybór");
    let phases: Vec<_> =
        journal["feelings"].as_array().unwrap().iter().map(|f| (f["phase"].clone(), f["name"].clone())).collect();
    assert_eq!(phases, [(json!("during"), json!("lęk")), (json!("after"), json!("lęk"))]);
    assert!(journal["elements"].as_array().unwrap().iter().any(|e| e["name"] == "rzeka"));
}

#[sqlx::test]
async fn rituals_keep_their_photos(db: PgPool) {
    let app = TestApp::new(db);
    let (ola, jan) = (app.sign_in("ola@example.com").await, app.sign_in("jan@example.com").await);
    let photo = "00000000-0000-4000-8000-0000000000cc";
    let sent = json!([
        record(
            DREAM,
            0,
            "ritual",
            json!({ "name": "Świeca", "about": "", "intention": "Spokój", "status": "planned", "prepared": "2026-12-30", "performed": null })
        ),
        record(
            OTHER,
            0,
            "synchronicity",
            json!({ "title": null, "text": "Spotkanie", "foreseen": "2026-12-20", "happened": "2026-12-30" })
        ),
        record("00000000-0000-4000-8000-0000000000dd", 0, "tie", json!({ "about_id": OTHER, "other_id": DREAM })),
        record(
            "00000000-0000-4000-8000-0000000000ee",
            0,
            "note",
            json!({ "kind": "observation", "dream_id": null, "element_id": null, "about_id": DREAM, "origin": null, "day": "2026-12-30", "text": "Lżej" })
        ),
        record(photo, 0, "photo", json!({ "about_id": DREAM })),
    ]);
    assert_eq!(app.push(&ola, sent).await["accepted"].as_array().unwrap().len(), 5);
    assert_eq!(app.get("/v1/sync?format=2", &ola).await["records"].as_array().unwrap().len(), 5);
    assert_eq!(app.get("/v1/sync", &ola).await["records"], json!([]), "an older app gets none of it");

    let send = async |method: Method, token: &str, id: &str, data: &[u8]| {
        let request = Request::builder().method(method).uri(format!("/v1/photos/{id}"));
        let request =
            request.header(header::AUTHORIZATION, format!("Bearer {token}")).body(Body::from(data.to_vec())).unwrap();
        let response = app.router.clone().oneshot(request).await.unwrap();
        (response.status(), response.into_body().collect().await.unwrap().to_bytes().to_vec())
    };
    let jpeg = b"\xff\xd8\xff invented".to_vec();
    assert_eq!(send(Method::GET, &ola, photo, b"").await.0, StatusCode::NOT_FOUND);
    assert_eq!(send(Method::PUT, &ola, photo, b"<html>").await.0, StatusCode::BAD_REQUEST);
    assert_eq!(send(Method::PUT, &ola, DREAM, &jpeg).await.0, StatusCode::NOT_FOUND, "a ritual is not a photo");
    assert_eq!(send(Method::PUT, &ola, photo, &vec![0xff; 3 << 20]).await.0, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(send(Method::PUT, &ola, photo, &jpeg).await.0, StatusCode::NO_CONTENT);
    assert_eq!(send(Method::GET, &ola, photo, b"").await, (StatusCode::OK, jpeg.clone()));
    let (chat, _) = app.connect("ola@example.com").await;
    for (token, wanted) in [(&jan, StatusCode::NOT_FOUND), (&chat, StatusCode::UNAUTHORIZED)] {
        assert_eq!(send(Method::GET, token, photo, b"").await.0, wanted);
        assert_eq!(send(Method::PUT, token, photo, &jpeg).await.0, wanted);
    }

    // The chat reads them through its own tools, and sees only its user's photos.
    let days = app.tool(&chat, "read_waking_days", json!({ "to": "2026-12-20" })).await.unwrap();
    assert_eq!((days["entries"].as_array().unwrap().len(), &days["entries"][0]["type"]), (1, &json!("synchronicity")));
    let connected = json!([{ "id": DREAM, "type": "ritual", "name": "Świeca" }]);
    assert_eq!(days["entries"][0]["connected"], connected);
    let days = app.tool(&chat, "read_waking_days", json!({})).await.unwrap();
    let ritual = days["entries"].as_array().unwrap().iter().find(|e| e["type"] == "ritual").unwrap();
    assert_eq!((&ritual["intention"], &ritual["notes"][0]["text"]), (&json!("Spokój"), &json!("Lżej")));
    assert_eq!(ritual["photos"], json!([photo]));
    let overview = app.tool(&chat, "journal_overview", json!({})).await.unwrap();
    assert_eq!((&overview["rituals"], &overview["synchronicities"]), (&json!(1), &json!(1)));
    let look = json!({ "name": "look_at_photo", "arguments": { "id": photo } });
    let (_, seen) = app.mcp(&chat, "tools/call", look.clone()).await;
    let image = &seen["result"]["content"][1];
    assert_eq!((&image["type"], &image["mimeType"]), (&json!("image"), &json!("image/jpeg")));
    assert_eq!(STANDARD.decode(image["data"].as_str().unwrap()).unwrap(), jpeg);
    let (others, _) = app.connect("jan@example.com").await;
    assert_eq!(app.mcp(&others, "tools/call", look.clone()).await.1["result"]["isError"], true);

    // A heavy one is made smaller.
    let mut noise = 1u32;
    let heavy = image::RgbImage::from_fn(1600, 1200, |_, _| {
        noise = noise.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        image::Rgb([(noise >> 8) as u8, (noise >> 16) as u8, (noise >> 24) as u8])
    });
    let mut file = std::io::Cursor::new(Vec::new());
    heavy.write_to(&mut file, image::ImageFormat::Jpeg).unwrap();
    sqlx::query("UPDATE photos SET data = $1").bind(file.get_ref()).execute(&app.db).await.unwrap();
    assert!(file.get_ref().len() > 500_000);
    let (_, seen) = app.mcp(&chat, "tools/call", look).await;
    let small = STANDARD.decode(seen["result"]["content"][1]["data"].as_str().unwrap()).unwrap();
    let small = image::load_from_memory(&small).unwrap();
    assert_eq!((small.width(), small.height()), (1000, 750));

    let mut gone = record(photo, 5, "photo", json!({ "about_id": DREAM }));
    gone["deleted_at"] = json!("2026-12-30T08:00:00Z");
    app.push(&ola, json!([gone])).await;
    assert_eq!(sqlx::query_scalar::<_, i64>("SELECT count(*) FROM photos").fetch_one(&app.db).await.unwrap(), 0);
}
