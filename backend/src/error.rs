use axum::{
    Json,
    extract::rejection::{JsonRejection, PathRejection, QueryRejection},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
};
use serde::Serialize;

pub type ApiResult<T> = Result<T, ApiError>;

#[derive(Debug)]
pub enum ApiError {
    BadRequest(String),
    Unauthorized,
    /// A Google ID token was refused.
    InvalidCredential(String),
    Forbidden(String),
    NotFound(String),
    Conflict(String),
    /// PMO refused a report; says why.
    ReportRejected(String),
    /// Ideas and bugs can't be reported now: PMO is not configured or does not answer.
    ReportsUnavailable,
    /// Seconds until the caller may call again.
    TooManyRequests(u64),
    /// A feature that is not configured on this server.
    Unavailable(String),
    Internal(anyhow::Error),
}

/// Every error response has this shape.
#[derive(Serialize)]
struct ErrorBody {
    error: &'static str,
    message: String,
}

impl ApiError {
    /// Its status, name and message; what went wrong inside goes to the log only.
    fn told(self) -> (StatusCode, &'static str, String) {
        match self {
            Self::BadRequest(m) => (StatusCode::BAD_REQUEST, "bad_request", m),
            Self::Unauthorized => (
                StatusCode::UNAUTHORIZED,
                "unauthorized",
                "missing, invalid or expired session or agent key; send `Authorization: Bearer <token>`".to_owned(),
            ),
            Self::InvalidCredential(m) => (StatusCode::UNAUTHORIZED, "unauthorized", m),
            Self::Forbidden(m) => (StatusCode::FORBIDDEN, "forbidden", m),
            Self::NotFound(m) => (StatusCode::NOT_FOUND, "not_found", m),
            Self::ReportRejected(m) => (StatusCode::UNPROCESSABLE_ENTITY, "report_rejected", m),
            Self::ReportsUnavailable => (
                StatusCode::SERVICE_UNAVAILABLE,
                "reports_unavailable",
                "reporting ideas and bugs is unavailable; try again later".to_owned(),
            ),
            Self::Conflict(m) => (StatusCode::CONFLICT, "conflict", m),
            Self::TooManyRequests(secs) => {
                (StatusCode::TOO_MANY_REQUESTS, "rate_limited", format!("too many requests; retry in {secs} s"))
            }
            Self::Unavailable(m) => (StatusCode::SERVICE_UNAVAILABLE, "unavailable", m),
            Self::Internal(e) => {
                // Not `{:?}`: Postgres puts whole rows, with what people wrote, in the details of its errors.
                tracing::error!("internal error: {e:#}");
                (StatusCode::INTERNAL_SERVER_ERROR, "internal", "internal error".to_owned())
            }
        }
    }

    /// What to tell a chat, which gets no status.
    pub fn message(self) -> String {
        self.told().2
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let wait = if let Self::TooManyRequests(secs) = self { Some(secs) } else { None };
        let (status, error, message) = self.told();
        let mut response = (status, Json(ErrorBody { error, message })).into_response();
        if let Some(secs) = wait {
            response.headers_mut().insert(header::RETRY_AFTER, secs.into());
        }
        response
    }
}

impl From<sqlx::Error> for ApiError {
    fn from(e: sqlx::Error) -> Self {
        Self::Internal(e.into())
    }
}

impl From<JsonRejection> for ApiError {
    fn from(r: JsonRejection) -> Self {
        Self::BadRequest(r.body_text())
    }
}

impl From<PathRejection> for ApiError {
    fn from(r: PathRejection) -> Self {
        Self::BadRequest(r.body_text())
    }
}

impl From<QueryRejection> for ApiError {
    fn from(r: QueryRejection) -> Self {
        Self::BadRequest(r.body_text())
    }
}
