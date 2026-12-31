use anyhow::{Context, Result};

pub struct Config {
    pub database_url: String,
    pub port: u16,
    pub public_url: Option<String>,
    /// OAuth client ID (Web application) for sign-in with Google; without it, nobody can sign in.
    pub google_client_id: Option<String>,
    /// Addresses of Google accounts that may sign in, separated by commas; without them, nobody can.
    pub allowed_emails: String,
    /// 64 hex characters for encrypting a chat's request for access. Without it a random one is used, and a request that
    /// began before a restart has to start over.
    pub key_secret: Option<String>,
    /// PMO, the issue tracker that ideas and bugs go to; without its URL and key, reporting is unavailable.
    pub pmo_api_url: Option<String>,
    pub pmo_api_key: Option<String>,
    /// The project's key in PMO.
    pub pmo_project: String,
    pub rate_limit_per_minute: u32,
}

impl Config {
    pub fn from_env() -> Result<Self> {
        Ok(Self {
            database_url: var("DATABASE_URL").context("DATABASE_URL is not set")?,
            port: var("PORT").map(|p| p.parse()).transpose().context("PORT")?.unwrap_or(8080),
            public_url: var("PUBLIC_URL").map(|u| u.trim_end_matches('/').to_owned()),
            google_client_id: var("GOOGLE_CLIENT_ID"),
            allowed_emails: var("ALLOWED_EMAILS").unwrap_or_default(),
            key_secret: var("KEY_SECRET"),
            pmo_api_url: var("PMO_API_URL"),
            pmo_api_key: var("PMO_API_KEY"),
            pmo_project: var("PMO_PROJECT").unwrap_or_else(|| "DREAMS".to_owned()),
            rate_limit_per_minute: var("RATE_LIMIT_PER_MINUTE")
                .map(|v| v.parse())
                .transpose()
                .context("RATE_LIMIT_PER_MINUTE")?
                .unwrap_or(300),
        })
    }
}

/// An environment variable, trimmed, treating empty values as unset.
fn var(name: &str) -> Option<String> {
    std::env::var(name).ok().map(|v| v.trim().to_owned()).filter(|v| !v.is_empty())
}
