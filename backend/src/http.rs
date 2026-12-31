use std::time::Duration;

use anyhow::Context;

/// A client for calling Google and PMO: 10 seconds per request.
pub fn client() -> anyhow::Result<reqwest::Client> {
    // The same TLS stack as the database: rustls with ring, no OpenSSL.
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();
    reqwest::Client::builder()
        .timeout(Duration::from_secs(10))
        .user_agent(concat!("dreams-api/", env!("CARGO_PKG_VERSION")))
        .build()
        .context("building the HTTP client")
}
