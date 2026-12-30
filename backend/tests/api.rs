use std::time::Duration;

use axum::{
    body::Body,
    http::{Request, StatusCode},
};
use dreams_api::{AppState, app};
use http_body_util::BodyExt;
use sqlx::{PgPool, postgres::PgPoolOptions};
use tower::ServiceExt;

async fn health(db: PgPool) -> (StatusCode, String) {
    let request = Request::get("/healthz").body(Body::empty()).unwrap();
    let response = app(AppState { db }).oneshot(request).await.unwrap();
    let status = response.status();
    let body = response.into_body().collect().await.unwrap().to_bytes();
    (status, String::from_utf8(body.to_vec()).unwrap())
}

#[sqlx::test]
async fn healthy_with_a_database(db: PgPool) {
    assert_eq!(health(db).await, (StatusCode::OK, r#"{"status":"ok"}"#.to_owned()));
}

#[tokio::test]
async fn unavailable_without_one_and_silent_about_the_reason() {
    let nowhere = PgPoolOptions::new()
        .acquire_timeout(Duration::from_millis(300))
        .connect_lazy("postgres://nobody:secret@127.0.0.1:9/none")
        .unwrap();
    assert_eq!(health(nowhere).await, (StatusCode::SERVICE_UNAVAILABLE, r#"{"status":"unavailable"}"#.to_owned()));
}
