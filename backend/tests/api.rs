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
use dreams_api::{
    AppState, app, auth::AllowedEmails, google::GoogleAuth, pmo::Pmo, ratelimit::RateLimiter, sealed::Sealer,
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
        (Method::GET, "/v1/me/agent-key"),
        (Method::POST, "/v1/me/agent-key"),
        (Method::GET, "/v1/sync"),
        (Method::POST, "/v1/sync"),
        (Method::GET, "/v1/journal"),
        (Method::POST, "/v1/proposals"),
        (Method::GET, "/v1/dream-proposals"),
        (Method::POST, "/v1/dream-proposals"),
        (Method::GET, "/v1/dream-proposals/report"),
        (Method::POST, "/v1/dream-proposals/decisions"),
        (Method::GET, "/v1/reports"),
        (Method::GET, "/v1/reports/options"),
        (Method::GET, "/v1/reports/DREAMS-1/comments"),
        (Method::POST, "/v1/reports"),
        (Method::POST, "/v1/auth/sign-out"),
    ] {
        for token in ["", "dreams_wrong", "dreams_agent_wrong"] {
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

    // The same id in another account is another record, and an agent can't reach over either.
    let answer = app.push(&jan, json!([dream(DREAM, 1, "Moje", "Mój sen")])).await;
    assert_eq!(answer["conflicts"], json!([]));
    assert_eq!(app.get("/v1/sync", &ola).await["records"][0]["body"]["title"], "Las");
    app.push(&ola, json!([dream(OTHER, 0, "Rzeka", "Płynę.")])).await;
    let key = app.post("/v1/me/agent-key", &jan, Value::Null).await["key"].as_str().unwrap().to_owned();
    assert_eq!(app.get("/v1/journal", &key).await["dreams"].as_array().unwrap().len(), 1);
    let proposal = json!({ "proposals": [{ "dream_id": OTHER, "type": "interpretation", "text": "x" }] });
    assert_eq!(app.call(Method::POST, "/v1/proposals", &key, proposal).await.0, StatusCode::BAD_REQUEST);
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
async fn an_agent_key_is_made_on_request_and_can_be_reset(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    assert_eq!(app.get("/v1/me/agent-key", &ola).await["key"], Value::Null, "looking makes none");
    let first = app.post("/v1/me/agent-key", &ola, Value::Null).await["key"].as_str().unwrap().to_owned();
    assert_eq!(app.get("/v1/me/agent-key", &ola).await["key"], *first);
    app.get("/v1/journal", &first).await;

    // It is not a session: no key, no signing out, no writing of the journal itself.
    for (method, path) in [
        (Method::GET, "/v1/me/agent-key"),
        (Method::POST, "/v1/me/agent-key"),
        (Method::POST, "/v1/auth/sign-out"),
        (Method::GET, "/v1/sync"),
        (Method::POST, "/v1/sync"),
        (Method::POST, "/v1/dream-proposals/decisions"),
    ] {
        assert_eq!(app.call(method, path, &first, json!({ "records": [] })).await.0, StatusCode::FORBIDDEN, "{path}");
    }

    let second = app.post("/v1/me/agent-key", &ola, Value::Null).await["key"].as_str().unwrap().to_owned();
    assert_ne!(first, second);
    assert_eq!(app.call(Method::GET, "/v1/journal", &first, Value::Null).await.0, StatusCode::UNAUTHORIZED);
    app.get("/v1/journal", &second).await;
    let plain: i64 = sqlx::query_scalar("SELECT count(*) FROM agent_keys WHERE sealed = convert_to($1, 'UTF8')")
        .bind(&second)
        .fetch_one(&app.db)
        .await
        .unwrap();
    assert_eq!(plain, 0);
}

#[sqlx::test]
async fn an_agent_only_proposes(db: PgPool) {
    let app = TestApp::new(db);
    let ola = app.sign_in("ola@example.com").await;
    let water = "00000000-0000-4000-8000-0000000000aa";
    app.push(&ola, json!([
        dream(DREAM, 0, "Las", "Idę przez las."),
        record(OTHER, 0, "dream", json!({ "kind": "not_remembered", "recall": null, "day": "2026-11-02", "day_certain": true, "title": null, "original": "" })),
        record(water, 0, "element", json!({ "kind": "symbol", "name": "Woda" })),
    ])).await;
    let key = app.post("/v1/me/agent-key", &ola, Value::Null).await["key"].as_str().unwrap().to_owned();

    let proposals = json!({ "proposals": [
        { "dream_id": DREAM, "type": "interpretation", "text": "Może chodzi o drogę." },
        { "dream_id": DREAM, "type": "feeling", "phase": "during", "name": " Spokój ", "intensity": "light" },
        { "dream_id": DREAM, "type": "element", "kind": "symbol", "name": "woda" },
        { "dream_id": DREAM, "type": "element", "kind": "place", "name": "las" },
    ] });
    assert_eq!(app.post("/v1/proposals", &key, proposals.clone()).await, json!({ "proposed": 4, "already_there": 0 }));
    assert_eq!(app.post("/v1/proposals", &key, proposals).await, json!({ "proposed": 0, "already_there": 4 }));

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
        let (status, _) = app.call(Method::POST, "/v1/proposals", &key, json!({ "proposals": [good, bad] })).await;
        assert!(status.is_client_error(), "{what}");
    }
    let journal = app.get("/v1/journal", &key).await;
    assert_eq!(journal["notes"].as_array().unwrap().len(), 1, "a refused set adds nothing");

    let november = app.get("/v1/journal?from=2026-11-01&to=2026-11-30", &key).await;
    assert_eq!((november["dreams"][0]["id"].as_str(), &november["notes"]), (Some(OTHER), &json!([])));
    let december = app.get("/v1/journal?from=2026-12-01", &key).await;
    assert_eq!((december["dreams"].as_array().unwrap().len(), december["feelings"].as_array().unwrap().len()), (1, 1));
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

async fn agent_of(app: &TestApp, token: &str) -> String {
    app.post("/v1/me/agent-key", token, Value::Null).await["key"].as_str().unwrap().to_owned()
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
    let key = agent_of(&app, &ola).await;
    let before = app.get("/v1/sync", &ola).await;

    let night = json!({ "source": "Zeszyt 2019", "external_id": "2", "kind": "not_remembered", "day": "2019-03-03", "day_certain": true });
    let import = json!({ "dreams": [full("1", "  Idę  przez las.\n"), night, full("3", "Coś zupełnie innego.")] });
    let mut dry = import.clone();
    dry["dry_run"] = json!(true);
    let checked = app.post("/v1/dream-proposals", &key, dry).await;
    assert_eq!((&checked["summary"]["proposed"], &checked["results"][0]["id"]), (&json!(3), &Value::Null));
    assert_eq!(checked["results"][0]["preview"]["title"], "Las");
    assert_eq!(app.get("/v1/dream-proposals", &key).await["items"], json!([]), "a dry run saves nothing");

    let answer = app.post("/v1/dream-proposals", &key, import.clone()).await;
    assert_eq!(
        answer["summary"],
        json!({ "received": 3, "proposed": 3, "already_there": 0, "invalid": 0, "with_possible_duplicates": 0 })
    );
    let again = app.post("/v1/dream-proposals", &key, import.clone()).await;
    assert_eq!((&again["summary"]["already_there"], &again["results"][0]["same_content"]), (&json!(3), &json!(true)));
    let mut changed = full("1", "Podmieniony tekst");
    changed["title"] = Value::Null;
    let other = app.post("/v1/dream-proposals", &key, json!({ "dreams": [changed] })).await;
    assert_eq!(
        (&other["results"][0]["outcome"], &other["results"][0]["same_content"]),
        (&json!("already_there"), &json!(false))
    );

    // Nothing of it is in the journal, for the phone or for the agent.
    assert_eq!(app.get("/v1/sync", &ola).await, before);
    assert_eq!(app.get("/v1/journal", &key).await["dreams"].as_array().unwrap().len(), 1);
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
        app.call(Method::POST, "/v1/dream-proposals/decisions", &key, decision.clone()).await.0,
        StatusCode::FORBIDDEN
    );
    let decided = app.post("/v1/dream-proposals/decisions", &ola, decision.clone()).await;
    assert_eq!((decided["accepted"].as_array().unwrap().len(), &decided["rejected"]), (2, &json!([ids[2]])));
    assert_eq!(app.post("/v1/dream-proposals/decisions", &ola, decision).await, decided, "asked twice, done once");
    let turned = app
        .post("/v1/dream-proposals/decisions", &ola, json!({ "accept": [{ "id": ids[2] }], "reject": [ids[0]] }))
        .await;
    assert_eq!(turned["decided_before"], json!([ids[2], ids[0]]));

    let id = &decided["accepted"][0]["dream_id"];
    let journal = app.get("/v1/journal", &key).await;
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
    let once_more = app.post("/v1/dream-proposals", &key, import).await;
    let statuses: Vec<_> = once_more["results"].as_array().unwrap().iter().map(|r| r["status"].clone()).collect();
    assert_eq!(json!(statuses), json!(["accepted", "accepted", "rejected"]), "nothing comes back");
    assert_eq!(
        app.get("/v1/dream-proposals/report", &key).await["sources"]["Zeszyt 2019"],
        json!({ "waiting": 0, "accepted": 2, "rejected": 1 })
    );
    assert_eq!(app.get("/v1/dream-proposals?status=accepted", &key).await["items"][0]["dream_id"], *id);
}

#[sqlx::test]
async fn an_import_tells_what_is_wrong_and_what_looks_the_same(db: PgPool) {
    let app = TestApp::new(db);
    let (ola, jan) = (app.sign_in("ola@example.com").await, app.sign_in("jan@example.com").await);
    app.push(&ola, json!([dream(DREAM, 0, "Las", "Idę przez las.")])).await;
    let key = agent_of(&app, &ola).await;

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
    let answer = app.post("/v1/dream-proposals", &key, json!({ "dreams": dreams })).await;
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
    assert_eq!(app.call(Method::POST, "/v1/dream-proposals", &key, many).await.0, StatusCode::BAD_REQUEST);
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

    // Their agent reports in their name too.
    let key = app.post("/v1/me/agent-key", ola, Value::Null).await["key"].as_str().unwrap().to_owned();
    assert_eq!(app.report(&key, &texts, &[]).await.0, StatusCode::CREATED);
    assert!(pmo.take_calls()[0].1.contains("ola@example.com"));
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
    let request = Request::get("/skills/dreams/SKILL.md").body(Body::empty()).unwrap();
    let guide = app.router.clone().oneshot(request).await.unwrap().into_body().collect().await.unwrap().to_bytes();
    let guide = String::from_utf8(guide.to_vec()).unwrap();
    assert!(guide.contains("https://dreams.test") && !guide.contains("<API_URL>"));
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
