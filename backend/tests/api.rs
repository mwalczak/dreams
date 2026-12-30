use std::{sync::Arc, time::Duration};

use axum::{
    Router,
    body::Body,
    http::{Method, Request, StatusCode, header},
};
use dreams_api::{AppState, app, auth::AllowedEmails, google::GoogleAuth, ratelimit::RateLimiter, sealed::Sealer};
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
    }
}

struct TestApp {
    router: Router,
    db: PgPool,
}

impl TestApp {
    fn new(db: PgPool) -> Self {
        Self { router: app(state(db.clone(), "ola@example.com, jan@example.com")), db }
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
