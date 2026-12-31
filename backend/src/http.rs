use std::time::Duration;

use anyhow::Context;

/// A client for calling Google and PMO: 10 seconds per request.
pub fn client() -> anyhow::Result<reqwest::Client> {
    builder().timeout(Duration::from_secs(10)).build().context("building the HTTP client")
}

/// A client that stays at the address it was given, and gives up sooner, as someone waits for the page.
pub fn client_without_redirects() -> anyhow::Result<reqwest::Client> {
    builder()
        .timeout(Duration::from_secs(5))
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .context("building the HTTP client")
}

/// A client for fetching the files that a chat gives, which goes only where `may` lets it. Each request sets its own time.
pub fn client_for_files(may: fn(&reqwest::Url) -> bool) -> anyhow::Result<reqwest::Client> {
    let policy = reqwest::redirect::Policy::custom(move |attempt| {
        if attempt.previous().len() <= 3 && may(attempt.url()) { attempt.follow() } else { attempt.stop() }
    });
    builder().connect_timeout(Duration::from_secs(5)).redirect(policy).build().context("building the HTTP client")
}

fn builder() -> reqwest::ClientBuilder {
    // The same TLS stack as the database: rustls with ring, no OpenSSL.
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();
    reqwest::Client::builder().user_agent(concat!("dreams-api/", env!("CARGO_PKG_VERSION")))
}
