use std::sync::Arc;

use anyhow::{Context, Result};

use dreams_api::{
    AppState, MIGRATOR, auth::AllowedEmails, config::Config, google::GoogleAuth, oauth::Clients, pmo::Pmo,
    ratelimit::RateLimiter, sealed::Sealer,
};
use sqlx::postgres::PgPoolOptions;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<()> {
    let filter = EnvFilter::try_from_default_env()
        .unwrap_or_else(|_| EnvFilter::new("info"))
        // Its messages can quote what a chat sent, which is from the journal.
        .add_directive("rmcp=off".parse()?);
    tracing_subscriber::fmt().with_env_filter(filter).init();
    let config = Config::from_env()?;
    let db = PgPoolOptions::new()
        .max_connections(10)
        .connect(&config.database_url)
        .await
        .context("connecting to the database")?;
    MIGRATOR.run(&db).await?;
    let pmo = match (config.pmo_api_url, config.pmo_api_key) {
        (Some(url), Some(key)) => Some(Arc::new(Pmo::new(url, key, config.pmo_project)?)),
        _ => {
            tracing::warn!("PMO_API_URL or PMO_API_KEY is not set; reporting ideas and bugs is unavailable");
            None
        }
    };
    if let Some(pmo) = pmo.clone() {
        tokio::spawn(async move { pmo.log_connection().await });
    }
    let state = AppState {
        db,
        public_url: config.public_url,
        allowed: AllowedEmails::new(&config.allowed_emails),
        rate_limiter: Arc::new(RateLimiter::new(config.rate_limit_per_minute)),
        google: config.google_client_id.map(GoogleAuth::new).transpose()?.map(Arc::new),
        sealer: match &config.key_secret {
            Some(secret) => Sealer::from_hex(secret)?,
            None => {
                tracing::warn!("KEY_SECRET is not set; agent keys can be shown only until the next restart");
                Sealer::new(rand::random())
            }
        },
        pmo,
        clients: Arc::new(Clients::new()?),
    };
    if state.google.is_none() || state.allowed.is_empty() {
        tracing::warn!("GOOGLE_CLIENT_ID or ALLOWED_EMAILS is not set; nobody can sign in");
    }
    let listener = tokio::net::TcpListener::bind(("0.0.0.0", config.port)).await?;
    tracing::info!(port = config.port, "listening");
    axum::serve(listener, dreams_api::app(state)).with_graceful_shutdown(shutdown()).await?;
    Ok(())
}

async fn shutdown() {
    let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()).expect("signal handler");
    tokio::select! {
        _ = tokio::signal::ctrl_c() => {},
        // In a deploy requests still come here for a moment, until Traefik knows that this one is going away.
        _ = term.recv() => tokio::time::sleep(std::time::Duration::from_secs(5)).await,
    }
}
