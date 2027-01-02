//! How a phone sends its changes and gets those of others; see `docs/synchronizacja.md`.
use axum::extract::State;
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sqlx::PgConnection;
use uuid::Uuid;

use crate::{
    AppState,
    auth::SignedInUser,
    error::{ApiError, ApiResult},
    extract::{Json, Query},
    records::{Body, Record},
};

/// The most records of one request.
const MAX_RECORDS: usize = 500;
pub const MAX_SYNC: usize = 16 * 1024 * 1024;

#[derive(Deserialize)]
pub struct Push {
    records: Vec<Change>,
}

#[derive(Deserialize)]
struct Change {
    id: Uuid,
    /// The version that the change was made to; 0 for a new record.
    revision: i64,
    created_at: DateTime<Utc>,
    changed_at: DateTime<Utc>,
    deleted_at: Option<DateTime<Utc>>,
    #[serde(flatten)]
    body: Body,
}

#[derive(Serialize)]
struct Accepted {
    id: Uuid,
    revision: i64,
}

#[derive(Serialize)]
pub struct Pushed {
    accepted: Vec<Accepted>,
    /// Records changed here in the meantime, as they are here. Nothing was done about those of the request.
    conflicts: Vec<Record>,
}

pub async fn push(
    State(state): State<AppState>,
    user: SignedInUser,
    Json(push): Json<Push>,
) -> ApiResult<Json<Pushed>> {
    if push.records.len() > MAX_RECORDS {
        return Err(ApiError::BadRequest(format!("at most {MAX_RECORDS} records at once")));
    }
    for (i, change) in push.records.iter().enumerate() {
        change.body.check().map_err(|m| ApiError::BadRequest(format!("records[{i}]: {m}")))?;
    }
    let mut tx = state.db.begin().await?;
    let mut last = lock(&mut tx, user.id).await?;
    let (mut accepted, mut conflicts) = (Vec::new(), Vec::new());
    for change in push.records {
        let (kind, body) = change.body.stored();
        let body = if change.deleted_at.is_some() { Value::Null } else { body };
        if let Some(now) = find(&mut tx, user.id, change.id).await? {
            // Sent again after an answer that never arrived.
            if now.kind == kind && now.body == body && now.deleted_at.is_some() == change.deleted_at.is_some() {
                accepted.push(Accepted { id: now.id, revision: now.revision });
                continue;
            }
            if now.revision != change.revision || now.kind != kind || rewrites(&now, &body) {
                conflicts.push(now);
                continue;
            }
        }
        last += 1;
        let record = Record {
            id: change.id,
            revision: last,
            created_at: change.created_at,
            changed_at: change.changed_at,
            deleted_at: change.deleted_at,
            kind,
            body,
        };
        store(&mut tx, user.id, &record).await?;
        if record.kind == "photo" && record.deleted_at.is_some() {
            super::photos::forget(&mut tx, user.id, record.id).await?;
        }
        accepted.push(Accepted { id: record.id, revision: record.revision });
    }
    unlock(&mut tx, user.id, last).await?;
    tx.commit().await?;
    Ok(Json(Pushed { accepted, conflicts }))
}

/// Whether the change would replace the original text of a dream, which stays as it was written.
fn rewrites(now: &Record, body: &Value) -> bool {
    let original = |b: &Value| b["original"].as_str().unwrap_or_default().to_owned();
    now.kind == "dream" && !body.is_null() && !original(&now.body).is_empty() && original(&now.body) != original(body)
}

/// Lets one change of a user's journal in at a time, and gives the number of the last one.
pub async fn lock(db: &mut PgConnection, user: Uuid) -> sqlx::Result<i64> {
    sqlx::query_scalar("SELECT last_revision FROM users WHERE id = $1 FOR UPDATE").bind(user).fetch_one(db).await
}

pub async fn unlock(db: &mut PgConnection, user: Uuid, last: i64) -> sqlx::Result<()> {
    sqlx::query("UPDATE users SET last_revision = $2 WHERE id = $1").bind(user).bind(last).execute(db).await?;
    Ok(())
}

async fn find(db: &mut PgConnection, user: Uuid, id: Uuid) -> sqlx::Result<Option<Record>> {
    sqlx::query_as("SELECT * FROM records WHERE user_id = $1 AND id = $2").bind(user).bind(id).fetch_optional(db).await
}

pub async fn store(db: &mut PgConnection, user: Uuid, r: &Record) -> sqlx::Result<()> {
    sqlx::query(
        "INSERT INTO records (user_id, id, kind, revision, created_at, changed_at, deleted_at, body)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
         ON CONFLICT (user_id, id) DO UPDATE SET revision = excluded.revision, changed_at = excluded.changed_at,
           deleted_at = excluded.deleted_at, body = excluded.body",
    )
    .bind(user)
    .bind(r.id)
    .bind(&r.kind)
    .bind(r.revision)
    .bind(r.created_at)
    .bind(r.changed_at)
    .bind(r.deleted_at)
    .bind(&r.body)
    .execute(db)
    .await?;
    Ok(())
}

#[derive(Deserialize)]
pub struct Since {
    #[serde(default)]
    since: i64,
    /// What the phone can read: 4 knows all, 3 all but the motifs, mottos and connections of the atlas, 2 not
    /// insights either, and an app from before 2027 says nothing here. It stops
    /// at a record it doesn't know, so it gets only the others, and reads everything again once it is updated.
    #[serde(default)]
    format: i32,
}

#[derive(Serialize)]
pub struct Pulled {
    records: Vec<Record>,
    /// There are more after the last of these.
    more: bool,
}

/// What changed after a revision, in order.
pub async fn pull(
    State(state): State<AppState>,
    user: SignedInUser,
    Query(Since { since, format }): Query<Since>,
) -> ApiResult<Json<Pulled>> {
    let mut records: Vec<Record> =
        sqlx::query_as(
            "SELECT * FROM records
             WHERE user_id = $1 AND revision > $2 AND ($4 >= 2 OR deleted_at IS NOT NULL OR NOT (
               kind IN ('ritual', 'synchronicity', 'tie', 'photo')
               OR coalesce(body->>'about_id', '') <> ''
               OR kind = 'note' AND body->>'kind' NOT IN ('edited', 'association', 'interpretation', 'reflection', 'meaning')
               OR coalesce(body->>'proposed', '') = 'true'
                 AND (kind = 'link' OR kind = 'note' AND body->>'kind' IN ('association', 'reflection'))
             ))
             AND ($4 >= 3 OR deleted_at IS NOT NULL OR NOT (
               kind = 'insight'
               OR body->>'about_id' IN (SELECT id::text FROM records WHERE user_id = $1 AND kind = 'insight')
             ))
             AND ($4 >= 4 OR deleted_at IS NOT NULL OR NOT (
               kind = 'element_link'
               OR kind = 'note' AND (body->>'kind' = 'motto'
                 OR coalesce(body->>'element_id', '') <> '' AND coalesce(body->>'proposed', '') = 'true')
               OR kind = 'element' AND (body->>'kind' = 'motif' OR coalesce(body->>'proposed', '') = 'true')
               OR kind = 'occurrence' AND body->>'element_id' IN (
                 SELECT id::text FROM records WHERE user_id = $1 AND kind = 'element' AND deleted_at IS NULL
                   AND (body->>'kind' = 'motif' OR coalesce(body->>'proposed', '') = 'true'))
             ))
             ORDER BY revision LIMIT $3",
        )
            .bind(user.id)
            .bind(since)
            .bind(MAX_RECORDS as i64 + 1)
            .bind(format)
            .fetch_all(&state.db)
            .await?;
    let more = records.len() > MAX_RECORDS;
    records.truncate(MAX_RECORDS);
    Ok(Json(Pulled { records, more }))
}
