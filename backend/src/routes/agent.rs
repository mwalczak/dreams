//! What a user's AI agent can do: read the journal and propose additions, each of which waits for the user's decision in
//! the app. The guide for agents is `skills/dreams/SKILL.md`.
use std::collections::{BTreeMap, HashMap, HashSet};

use axum::extract::State;
use chrono::{NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use uuid::Uuid;

use super::sync::{lock, store, unlock};
use crate::{
    AppState,
    auth::Principal,
    error::{ApiError, ApiResult},
    extract::{Json, Query},
    records::{Body, Element, ElementKind, Feeling, Intensity, Note, NoteKind, Occurrence, Origin, Phase, Record},
};

const MAX_PROPOSALS: usize = 200;

#[derive(Deserialize)]
pub struct Days {
    from: Option<NaiveDate>,
    to: Option<NaiveDate>,
}

/// The journal by kinds of records, without what was deleted. With days, only what is about the dreams and days between
/// them; elements always come whole.
pub async fn journal(
    State(state): State<AppState>,
    user: Principal,
    Query(days): Query<Days>,
) -> ApiResult<Json<BTreeMap<String, Vec<Value>>>> {
    let records = records(&mut *state.db.acquire().await?, user.id).await?;
    // Dates as text compare like dates.
    let (from, to) = (days.from.map(|d| d.to_string()), days.to.map(|d| d.to_string()));
    let within = |r: &Record| {
        r.body["day"].as_str().is_none_or(|day| {
            from.as_deref().is_none_or(|from| day >= from) && to.as_deref().is_none_or(|to| day <= to)
        })
    };
    let anchors: HashSet<String> = records
        .iter()
        .filter(|r| matches!(&*r.kind, "dream" | "check_in") && within(r))
        .map(|r| r.id.to_string())
        .collect();
    let there = |r: &Record| {
        let of = |field: &str| r.body[field].as_str().map(|id| anchors.contains(id));
        match &*r.kind {
            "dream" | "check_in" => within(r),
            "element" => true,
            // What is about a dream comes with it, whenever it was written.
            _ => of("dream_id").or(of("check_in_id")).unwrap_or_else(|| within(r)),
        }
    };
    let mut journal: BTreeMap<String, Vec<Value>> =
        ["dreams", "notes", "feelings", "check_ins", "elements", "occurrences", "links"]
            .map(|kind| (kind.to_owned(), Vec::new()))
            .into();
    for record in records.into_iter().filter(there) {
        let mut body = record.body;
        body["id"] = json!(record.id);
        journal.entry(format!("{}s", record.kind)).or_default().push(body);
    }
    Ok(Json(journal))
}

pub async fn records(db: &mut sqlx::PgConnection, user: Uuid) -> sqlx::Result<Vec<Record>> {
    sqlx::query_as("SELECT * FROM records WHERE user_id = $1 AND deleted_at IS NULL ORDER BY revision")
        .bind(user)
        .fetch_all(db)
        .await
}

#[derive(Deserialize)]
pub struct Proposals {
    proposals: Vec<Proposal>,
}

#[derive(Deserialize)]
struct Proposal {
    dream_id: Uuid,
    #[serde(flatten)]
    what: What,
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum What {
    /// A tidied version of the text, beside the original.
    Edited {
        text: String,
    },
    Interpretation {
        text: String,
    },
    Feeling {
        phase: Phase,
        name: String,
        intensity: Option<Intensity>,
    },
    Element {
        kind: ElementKind,
        name: String,
    },
}

#[derive(Serialize)]
pub struct Proposed {
    /// How many now wait for the user.
    proposed: usize,
    /// How many were there already, so nothing was added.
    already_there: usize,
}

/// Adds proposals, all together or none.
pub async fn propose(
    State(state): State<AppState>,
    user: Principal,
    Json(body): Json<Proposals>,
) -> ApiResult<Json<Proposed>> {
    if body.proposals.len() > MAX_PROPOSALS {
        return Err(ApiError::BadRequest(format!("at most {MAX_PROPOSALS} proposals at once")));
    }
    let mut tx = state.db.begin().await?;
    let mut last = lock(&mut tx, user.id).await?;
    let mut all: Vec<(Uuid, Body)> = Vec::new();
    let mut remembered = HashMap::new();
    for record in records(&mut tx, user.id).await? {
        if let Ok(body) = serde_json::from_value::<Body>(json!({ "kind": record.kind, "body": record.body })) {
            if let Body::Dream(dream) = &body {
                remembered.insert(record.id, dream.kind == crate::records::EntryKind::Dream);
            }
            all.push((record.id, body));
        }
    }
    let now = Utc::now();
    let day = now.date_naive();
    let (mut proposed, mut already_there) = (0, 0);
    let total = body.proposals.len();
    for (i, Proposal { dream_id, what }) in body.proposals.into_iter().enumerate() {
        let wrong = |m: &str| ApiError::BadRequest(format!("proposals[{i}]: {m}"));
        match remembered.get(&dream_id) {
            None => return Err(wrong("there is no dream with this dream_id")),
            Some(false) => return Err(wrong("this entry says that the dream was not remembered")),
            Some(true) => {}
        }
        let mut fresh: Vec<Body> = Vec::new();
        let note = |kind, text: String| {
            Body::Note(Note {
                kind,
                dream_id: Some(dream_id),
                element_id: None,
                origin: Some(Origin::Agent),
                day,
                text: text.trim().to_owned(),
                proposed: true,
            })
        };
        let filled = |text: &str| if text.trim().is_empty() { Err(wrong("it is empty")) } else { Ok(()) };
        match what {
            What::Edited { text } => {
                filled(&text)?;
                fresh.push(note(NoteKind::Edited, text));
            }
            What::Interpretation { text } => {
                filled(&text)?;
                fresh.push(note(NoteKind::Interpretation, text));
            }
            What::Feeling { phase, name, intensity } => {
                filled(&name)?;
                if phase == Phase::Awake {
                    return Err(wrong("a dream's feeling has the phase `during` or `after`"));
                }
                let name = name.trim().to_lowercase();
                let known = all.iter().any(|(_, b)| {
                    matches!(b, Body::Feeling(f) if f.dream_id == Some(dream_id) && f.phase == phase && f.name == name)
                });
                if !known {
                    fresh.push(Body::Feeling(Feeling {
                        dream_id: Some(dream_id),
                        check_in_id: None,
                        phase,
                        name,
                        intensity,
                        // After those the user wrote.
                        position: 1000 + i as i32,
                        proposed: true,
                    }));
                }
            }
            What::Element { kind, name } => {
                filled(&name)?;
                let name = name.trim().to_owned();
                let same = |b: &Body| matches!(b, Body::Element(e) if e.kind == kind && e.name.to_lowercase() == name.to_lowercase());
                let element_id = match all.iter().find(|(_, b)| same(b)) {
                    Some((id, _)) => *id,
                    None => {
                        let id = Uuid::now_v7();
                        let element = Body::Element(Element { kind, name });
                        element.check().map_err(|m| wrong(&m))?;
                        last += 1;
                        store(&mut tx, user.id, &record(id, last, now, &element)).await?;
                        all.push((id, element));
                        id
                    }
                };
                let known = all.iter().any(
                    |(_, b)| matches!(b, Body::Occurrence(o) if o.dream_id == dream_id && o.element_id == element_id),
                );
                if !known {
                    fresh.push(Body::Occurrence(Occurrence { dream_id, element_id, proposed: true }));
                }
            }
        }
        if fresh.is_empty() {
            already_there += 1;
        }
        for body in fresh {
            body.check().map_err(|m| wrong(&m))?;
            // The same text sent twice.
            if all.iter().any(|(_, b)| *b == body) {
                already_there += 1;
                continue;
            }
            last += 1;
            let id = Uuid::now_v7();
            store(&mut tx, user.id, &record(id, last, now, &body)).await?;
            all.push((id, body));
            proposed += 1;
        }
    }
    debug_assert_eq!(proposed + already_there, total);
    unlock(&mut tx, user.id, last).await?;
    tx.commit().await?;
    Ok(Json(Proposed { proposed, already_there }))
}

pub fn record(id: Uuid, revision: i64, now: chrono::DateTime<Utc>, body: &Body) -> Record {
    let (kind, body) = body.stored();
    Record { id, revision, created_at: now, changed_at: now, deleted_at: None, kind, body }
}
