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

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let (status, error, message) = match self {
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
                let body =
                    ErrorBody { error: "rate_limited", message: format!("too many requests; retry in {secs} s") };
                return (StatusCode::TOO_MANY_REQUESTS, [(header::RETRY_AFTER, secs.to_string())], Json(body))
                    .into_response();
            }
            Self::Unavailable(m) => (StatusCode::SERVICE_UNAVAILABLE, "unavailable", m),
            Self::Internal(e) => {
                // Not `{:?}`: Postgres puts whole rows, with what people wrote, in the details of its errors.
                tracing::error!("internal error: {e:#}");
                (StatusCode::INTERNAL_SERVER_ERROR, "internal", "internal error".to_owned())
            }
        };
        (status, Json(ErrorBody { error, message })).into_response()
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
