//! Who may use the API, and sessions.
//!
//! Only people on the list of `ALLOWED_EMAILS` get in, checked with every request, so taking someone off the list ends
//! their access at once. The app gets a session by signing in with Google and sends it as `Authorization: Bearer`.
//!
//! A chat connected over MCP gets tokens of its own (`oauth.rs`), which work only there: it reads that user's journal,
//! proposes additions to it, and reports ideas and bugs of the app, but can't write the journal itself.
use axum::{
    extract::FromRequestParts,
    http::{HeaderMap, header, request::Parts},
};
use chrono::{DateTime, TimeDelta, Utc};
use serde::Serialize;
use sha2::{Digest, Sha256};
use sqlx::PgConnection;
use uuid::Uuid;

use crate::{AppState, error::ApiError};

const SESSION_DAYS: i64 = 90;

/// The addresses that may sign in. An empty list lets nobody in.
#[derive(Clone, Default)]
pub struct AllowedEmails(Vec<String>);

impl AllowedEmails {
    /// From addresses separated by commas, semicolons or spaces, or in lines.
    pub fn new(list: &str) -> Self {
        Self(list.split([',', ';', ' ', '\t', '\r', '\n']).map(email_key).filter(|e| !e.is_empty()).collect())
    }

    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    pub fn has(&self, email: &str) -> bool {
        self.0.contains(&email_key(email))
    }
}

/// The form in which e-mail addresses are compared: lower case and, for Gmail, without the dots and `+tag` that Gmail
/// ignores.
fn email_key(email: &str) -> String {
    let email = email.trim().to_lowercase();
    match email.rsplit_once('@') {
        Some((name, "gmail.com" | "googlemail.com")) => {
            let name = name.split('+').next().unwrap_or_default().replace('.', "");
            format!("{name}@gmail.com")
        }
        _ => email,
    }
}

#[derive(Serialize)]
pub struct Session {
    pub token: String,
    pub expires_at: DateTime<Utc>,
}

pub fn hash_token(token: &str) -> Vec<u8> {
    Sha256::digest(token.as_bytes()).to_vec()
}

pub fn random_token(prefix: &str) -> String {
    format!("{prefix}{}", hex::encode(rand::random::<[u8; 32]>()))
}

/// Starts a session, clearing away the user's expired ones.
pub async fn create_session(db: &mut PgConnection, user_id: Uuid) -> sqlx::Result<Session> {
    sqlx::query("DELETE FROM sessions WHERE user_id = $1 AND expires_at < now()")
        .bind(user_id)
        .execute(&mut *db)
        .await?;
    let token = random_token("dreams_");
    let expires_at = Utc::now() + TimeDelta::days(SESSION_DAYS);
    sqlx::query("INSERT INTO sessions (id, user_id, hash, expires_at) VALUES ($1, $2, $3, $4)")
        .bind(Uuid::now_v7())
        .bind(user_id)
        .bind(hash_token(&token))
        .bind(expires_at)
        .execute(db)
        .await?;
    Ok(Session { token, expires_at })
}

/// Who is calling: a user, from the app or through a chat.
#[derive(Clone, sqlx::FromRow)]
pub struct Principal {
    pub id: Uuid,
    pub email: String,
    /// The session, or the chat's grant.
    credential_id: Uuid,
}

fn bearer(headers: &HeaderMap) -> Result<&str, ApiError> {
    headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .map(str::trim)
        .ok_or(ApiError::Unauthorized)
}

impl Principal {
    /// The user of a chat connected over MCP, by its access token. A session does not work here.
    pub async fn of_chat(headers: &HeaderMap, state: &AppState) -> Result<Self, ApiError> {
        let user: Self = sqlx::query_as(
            "SELECT u.id, u.email, g.id AS credential_id
             FROM oauth_tokens t JOIN oauth_grants g ON g.id = t.grant_id JOIN users u ON u.id = g.user_id
             WHERE t.hash = $1 AND t.kind = 'access' AND t.expires_at > now()",
        )
        .bind(hash_token(bearer(headers)?))
        .fetch_optional(&state.db)
        .await?
        .filter(|u: &Self| state.allowed.has(&u.email))
        .ok_or(ApiError::Unauthorized)?;
        state.rate_limiter.check(user.credential_id).map_err(ApiError::TooManyRequests)?;
        sqlx::query(
            "UPDATE oauth_grants SET last_used_at = now()
             WHERE id = $1 AND (last_used_at IS NULL OR last_used_at < now() - interval '1 minute')",
        )
        .bind(user.credential_id)
        .execute(&state.db)
        .await?;
        Ok(user)
    }
}

/// Only from a session: a chat's token opens nothing outside `/mcp`.
impl FromRequestParts<AppState> for Principal {
    type Rejection = ApiError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self, Self::Rejection> {
        let user: Self = sqlx::query_as(
            "SELECT u.id, u.email, s.id AS credential_id
             FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.hash = $1 AND s.expires_at > now()",
        )
        .bind(hash_token(bearer(&parts.headers)?))
        .fetch_optional(&state.db)
        .await?
        .filter(|u: &Self| state.allowed.has(&u.email))
        .ok_or(ApiError::Unauthorized)?;
        state.rate_limiter.check(user.credential_id).map_err(ApiError::TooManyRequests)?;
        Ok(user)
    }
}

/// A user signed in to the app. What takes it is never open to a chat.
pub struct SignedInUser {
    pub id: Uuid,
    pub session_id: Uuid,
}

impl FromRequestParts<AppState> for SignedInUser {
    type Rejection = ApiError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self, Self::Rejection> {
        let user = Principal::from_request_parts(parts, state).await?;
        Ok(Self { id: user.id, session_id: user.credential_id })
    }
}

#[cfg(test)]
mod tests {
    use super::AllowedEmails;

    #[test]
    fn who_may_sign_in() {
        let allowed = AllowedEmails::new(" Jan.Kowalski@GMail.com, ola@example.com;\nx@example.com,");
        assert!(
            allowed.has("jankowalski+sny@googlemail.com")
                && allowed.has("OLA@example.com")
                && allowed.has("x@example.com")
        );
        assert!(!allowed.has("o.la@example.com") && !allowed.has(""));
        assert!(AllowedEmails::new(" , ").is_empty() && !AllowedEmails::default().has("ola@example.com"));
    }
}
