mod agent;
mod auth;
mod dreams;
mod mcp;
mod oauth;
mod reports;
mod sync;

use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, State},
    http::{HeaderValue, StatusCode, header},
    routing::{delete, get, post},
};
use serde_json::{Value, json};
use tower_http::set_header::SetResponseHeaderLayer;

use crate::AppState;

/// The guide AI agents follow, served with this server's address filled in. It says nothing about anyone.
const AGENT_GUIDE: &str = include_str!("../../skills/dreams/SKILL.md");

/// These work without signing in: the health check, how to sign in, signing in (also for chats, `/oauth`), and the guide
/// for agents. None of them tells anything about anyone's journal. Every other one takes a `SignedInUser` or a `Principal`.
pub fn app(state: AppState) -> Router {
    let guide = AGENT_GUIDE.replace("<API_URL>", state.public_url.as_deref().unwrap_or(""));
    let fixed = |name, value| SetResponseHeaderLayer::overriding(name, HeaderValue::from_static(value));
    Router::new()
        .route("/healthz", get(healthz))
        .route("/v1/auth/config", get(auth::config))
        .route("/v1/auth/google", post(auth::google).layer(DefaultBodyLimit::max(auth::MAX_SIGN_IN)))
        .route(
            "/skills/dreams/SKILL.md",
            get(move || async move { ([(header::CONTENT_TYPE, "text/markdown; charset=utf-8")], guide) }),
        )
        .route("/v1/auth/sign-out", post(auth::sign_out))
        .route("/v1/me", get(auth::me))
        .route("/v1/me/agent-key", get(auth::agent_key).post(auth::reset_agent_key))
        .route("/v1/me/connections", get(oauth::connections))
        .route("/v1/me/connections/{id}", delete(oauth::disconnect))
        .route("/v1/sync", get(sync::pull).post(sync::push).layer(DefaultBodyLimit::max(sync::MAX_SYNC)))
        .route("/v1/journal", get(agent::journal))
        .route("/v1/proposals", post(agent::propose))
        .route(
            "/v1/dream-proposals",
            get(dreams::list).post(dreams::propose).layer(DefaultBodyLimit::max(dreams::MAX_IMPORT)),
        )
        .route("/v1/dream-proposals/report", get(dreams::report))
        .route("/v1/dream-proposals/decisions", post(dreams::decide))
        .route("/v1/reports/options", get(reports::options))
        .route("/v1/reports", get(reports::list).post(reports::create).layer(DefaultBodyLimit::max(reports::MAX_BODY)))
        .route("/v1/reports/{key}/comments", get(reports::comments))
        .merge(oauth::routes())
        .merge(mcp::routes(&state))
        // Clients that know it never send a key without encryption, and nothing private stays in a cache on the way.
        .layer(fixed(header::STRICT_TRANSPORT_SECURITY, "max-age=31536000"))
        .layer(fixed(header::X_CONTENT_TYPE_OPTIONS, "nosniff"))
        .layer(fixed(header::CACHE_CONTROL, "no-store"))
        .with_state(state)
}

/// Says whether the API can reach its database, without telling why it can't.
async fn healthz(State(state): State<AppState>) -> (StatusCode, Json<Value>) {
    match sqlx::query("SELECT 1").execute(&state.db).await {
        Ok(_) => (StatusCode::OK, Json(json!({ "status": "ok" }))),
        Err(e) => {
            tracing::error!(error = %e, "the database does not answer");
            (StatusCode::SERVICE_UNAVAILABLE, Json(json!({ "status": "unavailable" })))
        }
    }
}
