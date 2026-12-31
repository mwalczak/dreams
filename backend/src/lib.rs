pub mod alike;
pub mod auth;
mod browse;
pub mod config;
pub mod error;
mod extract;
pub mod google;
mod http;
pub mod oauth;
pub mod pmo;
pub mod ratelimit;
pub mod records;
mod routes;
pub mod sealed;

use std::sync::Arc;

use sqlx::PgPool;

pub use routes::app;

pub static MIGRATOR: sqlx::migrate::Migrator = sqlx::migrate!();

#[derive(Clone)]
pub struct AppState {
    pub db: PgPool,
    /// Public base URL of the API, for the guide for agents.
    pub public_url: Option<String>,
    /// Who may use the API (`ALLOWED_EMAILS`).
    pub allowed: auth::AllowedEmails,
    /// Requests per session or agent key per minute.
    pub rate_limiter: Arc<ratelimit::RateLimiter>,
    /// Sign-in with Google; `None` when `GOOGLE_CLIENT_ID` is not set.
    pub google: Option<Arc<google::GoogleAuth>>,
    /// Encrypts agent keys, so people can see theirs again (`KEY_SECRET`).
    pub sealer: sealed::Sealer,
    /// Where reports go; `None` when `PMO_API_URL` or `PMO_API_KEY` is not set.
    pub pmo: Option<Arc<pmo::Pmo>>,
    /// The chats that may ask a user for access to their journal.
    pub clients: Arc<oauth::Clients>,
}
