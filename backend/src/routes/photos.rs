//! What is in the photos of the journal, apart from its records: a phone sends and fetches them one by one.
use axum::{
    body::Bytes,
    extract::State,
    http::{StatusCode, header},
    response::IntoResponse,
};
use sqlx::PgConnection;
use uuid::Uuid;

use crate::{
    AppState,
    auth::SignedInUser,
    error::{ApiError, ApiResult},
    extract::Path,
};

/// The app makes them smaller than 1 MB.
pub const MAX_PHOTO: usize = 2 * 1024 * 1024;

fn unknown() -> ApiError {
    ApiError::NotFound("there is no such photo".to_owned())
}

/// Saves a photo whose record is already here. It never changes, so one sent again is left as it was.
pub async fn put(
    State(state): State<AppState>,
    user: SignedInUser,
    Path(id): Path<Uuid>,
    data: Bytes,
) -> ApiResult<StatusCode> {
    if !data.starts_with(&[0xff, 0xd8, 0xff]) {
        return Err(ApiError::BadRequest("it is not a JPEG picture".to_owned()));
    }
    let mut tx = state.db.begin().await?;
    let there: Option<i32> = sqlx::query_scalar(
        "SELECT 1 FROM records WHERE user_id = $1 AND id = $2 AND kind = 'photo' AND deleted_at IS NULL FOR SHARE",
    )
    .bind(user.id)
    .bind(id)
    .fetch_optional(&mut *tx)
    .await?;
    there.ok_or_else(unknown)?;
    sqlx::query("INSERT INTO photos (user_id, id, data) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING")
        .bind(user.id)
        .bind(id)
        .bind(&data[..])
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}

pub async fn get(
    State(state): State<AppState>,
    user: SignedInUser,
    Path(id): Path<Uuid>,
) -> ApiResult<impl IntoResponse> {
    let data: Option<Vec<u8>> = sqlx::query_scalar("SELECT data FROM photos WHERE user_id = $1 AND id = $2")
        .bind(user.id)
        .bind(id)
        .fetch_optional(&state.db)
        .await?;
    Ok(([(header::CONTENT_TYPE, "image/jpeg")], data.ok_or_else(unknown)?))
}

pub async fn forget(db: &mut PgConnection, user: Uuid, id: Uuid) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM photos WHERE user_id = $1 AND id = $2").bind(user).bind(id).execute(db).await?;
    Ok(())
}
