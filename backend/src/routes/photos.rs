//! What is in the photos of the journal, apart from its records: a phone sends and fetches them one by one.
use std::io::Cursor;

use axum::{
    body::Bytes,
    extract::State,
    http::{StatusCode, header},
    response::IntoResponse,
};
use image::{ImageFormat, ImageReader, Limits};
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

/// Chats are said to refuse an answer of more than about 1 MB, and a picture grows by a third on its way.
const MAX_FOR_CHAT: usize = 500_000;
/// The longer side of one that has to be made smaller, in pixels.
const SIDE_FOR_CHAT: u32 = 1000;

/// A photo for a chat: smaller when it is heavy.
pub async fn for_chat(state: &AppState, user: Uuid, id: Uuid) -> ApiResult<Vec<u8>> {
    let data: Option<Vec<u8>> = sqlx::query_scalar("SELECT data FROM photos WHERE user_id = $1 AND id = $2")
        .bind(user)
        .bind(id)
        .fetch_optional(&state.db)
        .await?;
    let data = data.ok_or_else(|| {
        ApiError::NotFound("there is no such photo, or the phone hasn't sent it yet; ids are in `photos`".to_owned())
    })?;
    if data.len() <= MAX_FOR_CHAT {
        return Ok(data);
    }
    let smaller = tokio::task::spawn_blocking(move || smaller(data)).await.map_err(|e| ApiError::Internal(e.into()))?;
    smaller.map_err(|_| ApiError::BadRequest("the photo can't be made small enough to show here".to_owned()))
}

fn smaller(data: Vec<u8>) -> image::ImageResult<Vec<u8>> {
    let mut reader = ImageReader::with_format(Cursor::new(data), ImageFormat::Jpeg);
    let mut limits = Limits::default();
    limits.max_alloc = Some(64 * 1024 * 1024);
    reader.limits(limits);
    let mut small = Cursor::new(Vec::new());
    reader.decode()?.thumbnail(SIDE_FOR_CHAT, SIDE_FOR_CHAT).write_to(&mut small, ImageFormat::Jpeg)?;
    Ok(small.into_inner())
}

pub async fn forget(db: &mut PgConnection, user: Uuid, id: Uuid) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM photos WHERE user_id = $1 AND id = $2").bind(user).bind(id).execute(db).await?;
    Ok(())
}
