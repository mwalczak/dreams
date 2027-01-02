//! What a connected chat can do with the journal (`mcp.rs`): read it, and propose additions, each of which waits for the
//! user's decision in the app.
use std::collections::{HashMap, HashSet};

use axum::extract::State;
use chrono::{Days, NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use serde_json::json;
use uuid::Uuid;

use super::sync::{lock, store, unlock};
use crate::{
    AppState,
    auth::Principal,
    error::{ApiError, ApiResult},
    extract::Json,
    records::{
        Body, Element, ElementKind, ElementLink, Feeling, Insight, Intensity, Link, Note, NoteKind, Occurrence, Origin,
        Phase, Record, Tie,
    },
};

const MAX_PROPOSALS: usize = 200;

/// The journal without what was deleted.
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
    /// Needed by all but a summary, an insight and an entry of the atlas.
    dream_id: Option<Uuid>,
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
    Title {
        text: String,
    },
    /// Written down from what the user said in the conversation; the same with a reflection.
    Association {
        text: String,
    },
    Reflection {
        text: String,
    },
    Interpretation {
        text: String,
        /// `archive` for an old one from the user's notes, and `agent`, also when left out, for a new one.
        origin: Option<Origin>,
    },
    /// Connects the dream with another.
    Link {
        other_id: Uuid,
        why: String,
    },
    /// Of a month, `2026-12`.
    Summary {
        month: String,
        text: String,
    },
    /// Something that the user understood about themselves, as they said it. Its `interpretation` is the chat's, and apart.
    Insight {
        text: String,
        context: Option<String>,
        day: Option<NaiveDate>,
        day_certain: Option<bool>,
        #[serde(default)]
        dream_ids: Vec<Uuid>,
        interpretation: Option<String>,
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
    /// Of the user's own dictionary: a new one, or more for one that is there. Each part is decided about on its own.
    AtlasEntry {
        kind: ElementKind,
        name: String,
        /// The user's own words, and so are the next two.
        meaning: Option<String>,
        #[serde(default)]
        associations: Vec<String>,
        motto: Option<String>,
        /// The chat's.
        hypothesis: Option<String>,
        #[serde(default)]
        related: Vec<Related>,
        #[serde(default)]
        dream_ids: Vec<Uuid>,
    },
}

#[derive(Deserialize)]
struct Related {
    kind: ElementKind,
    name: String,
    why: String,
}

/// The id of an element with this name, or a new one, which is added to `new`.
fn element(all: &[(Uuid, Body)], new: &mut Vec<(Uuid, Body)>, kind: ElementKind, name: &str, proposed: bool) -> Uuid {
    let name = name.split_whitespace().collect::<Vec<_>>().join(" ");
    let same =
        |b: &Body| matches!(b, Body::Element(e) if e.kind == kind && e.name.to_lowercase() == name.to_lowercase());
    if let Some((id, _)) = all.iter().chain(new.iter()).find(|(_, b)| same(b)) {
        return *id;
    }
    let id = Uuid::now_v7();
    new.push((id, Body::Element(Element { kind, name, proposed })));
    id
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
        match dream_id.map(|id| remembered.get(&id)) {
            None if matches!(what, What::Summary { .. } | What::Insight { .. } | What::AtlasEntry { .. }) => {}
            Some(_) if matches!(what, What::Summary { .. }) => {
                return Err(wrong("a summary is about a month, so it has no dream_id"));
            }
            Some(_) if matches!(what, What::Insight { .. }) => {
                return Err(wrong("an insight names its dreams in dream_ids, not in dream_id"));
            }
            Some(_) if matches!(what, What::AtlasEntry { .. }) => {
                return Err(wrong("an entry of the atlas names its dreams in dream_ids, not in dream_id"));
            }
            None | Some(None) => return Err(wrong("there is no dream with this dream_id")),
            Some(Some(false)) if !matches!(what, What::Reflection { .. }) => {
                return Err(wrong("this entry says that the dream was not remembered"));
            }
            _ => {}
        }
        let mut fresh: Vec<Body> = Vec::new();
        let note = |kind, origin, day, text: String| {
            Body::Note(Note {
                kind,
                dream_id,
                element_id: None,
                about_id: None,
                origin: Some(origin),
                day,
                text: text.trim().to_owned(),
                proposed: true,
            })
        };
        let filled = |text: &str| if text.trim().is_empty() { Err(wrong("it is empty")) } else { Ok(()) };
        match what {
            What::Edited { text } => {
                filled(&text)?;
                fresh.push(note(NoteKind::Edited, Origin::Agent, day, text));
            }
            What::Title { text } => {
                filled(&text)?;
                let text = text.split_whitespace().collect::<Vec<_>>().join(" ");
                let has = |(id, b): &(Uuid, Body)| {
                    Some(*id) == dream_id && matches!(b, Body::Dream(d) if d.title.as_deref() == Some(&*text))
                };
                if !all.iter().any(has) {
                    fresh.push(note(NoteKind::Title, Origin::Agent, day, text));
                }
            }
            What::Association { text } => {
                filled(&text)?;
                fresh.push(note(NoteKind::Association, Origin::Agent, day, text));
            }
            What::Reflection { text } => {
                filled(&text)?;
                fresh.push(note(NoteKind::Reflection, Origin::Agent, day, text));
            }
            What::Interpretation { text, origin } => {
                filled(&text)?;
                let origin = origin.unwrap_or(Origin::Agent);
                if !matches!(origin, Origin::Agent | Origin::Archive) {
                    return Err(wrong("origin: an interpretation is `agent`, a new one, or `archive`, an old one"));
                }
                fresh.push(note(NoteKind::Interpretation, origin, day, text));
            }
            What::Summary { month, text } => {
                filled(&text)?;
                let first = NaiveDate::parse_from_str(&format!("{month}-01"), "%Y-%m-%d")
                    .ok()
                    .filter(|first| *first <= day + Days::new(1))
                    .ok_or_else(|| wrong("month: it is like `2026-12` and not in the future"))?;
                fresh.push(note(NoteKind::Summary, Origin::Agent, first, text));
            }
            What::Insight { text, context, day: when, day_certain, dream_ids, interpretation } => {
                filled(&text)?;
                if when.is_some_and(|when| when > day + Days::new(1)) {
                    return Err(wrong("day: it can't be in the future"));
                }
                if dream_ids.iter().any(|id| remembered.get(id) != Some(&true)) {
                    return Err(wrong("dream_ids: each has to be a dream of the journal"));
                }
                let text = text.trim().to_owned();
                if all.iter().any(|(_, b)| matches!(b, Body::Insight(i) if i.text == text && i.day == when)) {
                    already_there += 1;
                    continue;
                }
                let about = Uuid::now_v7();
                let insight = Body::Insight(Insight {
                    text,
                    context: context.unwrap_or_default().trim().to_owned(),
                    day: when,
                    day_certain: day_certain.unwrap_or(true),
                    origin: Some(Origin::Agent),
                    proposed: true,
                });
                let mut parts = vec![(about, insight)];
                let dreams: HashSet<Uuid> = dream_ids.into_iter().collect();
                parts.extend(
                    dreams.into_iter().map(|other_id| (Uuid::now_v7(), Body::Tie(Tie { about_id: about, other_id }))),
                );
                // Decided about on its own, so it never passes for the user's words.
                if let Some(text) = interpretation.filter(|text| !text.trim().is_empty()) {
                    let Body::Note(note) = note(NoteKind::Interpretation, Origin::Agent, day, text) else {
                        unreachable!()
                    };
                    parts.push((Uuid::now_v7(), Body::Note(Note { about_id: Some(about), ..note })));
                }
                for (id, body) in parts {
                    body.check().map_err(|m| wrong(&m))?;
                    last += 1;
                    store(&mut tx, user.id, &record(id, last, now, &body)).await?;
                    all.push((id, body));
                }
                proposed += 1;
                continue;
            }
            What::Link { other_id, why } => {
                filled(&why)?;
                let dream_id = dream_id.expect("checked above");
                if other_id == dream_id || remembered.get(&other_id) != Some(&true) {
                    return Err(wrong("other_id: it has to be another dream of the journal"));
                }
                let pair = [dream_id, other_id];
                let known =
                    |b: &Body| matches!(b, Body::Link(l) if pair.contains(&l.dream_id) && pair.contains(&l.other_id));
                if !all.iter().any(|(_, b)| known(b)) {
                    let why = Some(why.trim().to_owned());
                    fresh.push(Body::Link(Link { dream_id, other_id, why, proposed: true }));
                }
            }
            What::Feeling { phase, name, intensity } => {
                filled(&name)?;
                if phase == Phase::Awake {
                    return Err(wrong("a dream's feeling has the phase `during` or `after`"));
                }
                let name = name.trim().to_lowercase();
                let known = all.iter().any(|(_, b)| {
                    matches!(b, Body::Feeling(f) if f.dream_id == dream_id && f.phase == phase && f.name == name)
                });
                if !known {
                    fresh.push(Body::Feeling(Feeling {
                        dream_id,
                        check_in_id: None,
                        about_id: None,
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
                let dream_id = dream_id.expect("checked above");
                let mut new = Vec::new();
                let element_id = element(&all, &mut new, kind, &name, false);
                for (id, body) in new {
                    body.check().map_err(|m| wrong(&m))?;
                    last += 1;
                    store(&mut tx, user.id, &record(id, last, now, &body)).await?;
                    all.push((id, body));
                }
                let known = all.iter().any(
                    |(_, b)| matches!(b, Body::Occurrence(o) if o.dream_id == dream_id && o.element_id == element_id),
                );
                if !known {
                    fresh.push(Body::Occurrence(Occurrence { dream_id, element_id, proposed: true }));
                }
            }
            What::AtlasEntry { kind, name, meaning, associations, motto, hypothesis, related, dream_ids } => {
                filled(&name)?;
                if dream_ids.iter().any(|id| remembered.get(id) != Some(&true)) {
                    return Err(wrong("dream_ids: each has to be a dream of the journal"));
                }
                let mut new = Vec::new();
                let element_id = element(&all, &mut new, kind, &name, true);
                let mut parts = Vec::new();
                let texts = (meaning.into_iter().map(|t| (NoteKind::Meaning, t)))
                    .chain(associations.into_iter().map(|t| (NoteKind::Association, t)))
                    .chain(motto.into_iter().map(|t| (NoteKind::Motto, t)))
                    // Decided about on its own, so it never passes for the user's words.
                    .chain(hypothesis.into_iter().map(|t| (NoteKind::Interpretation, t)));
                for (kind, text) in texts.filter(|(_, text)| !text.trim().is_empty()) {
                    let Body::Note(note) = note(kind, Origin::Agent, day, text) else { unreachable!() };
                    parts.push(Body::Note(Note { element_id: Some(element_id), ..note }));
                }
                for Related { kind, name, why } in related {
                    filled(&name)?;
                    filled(&why)?;
                    let other_id = element(&all, &mut new, kind, &name, true);
                    if other_id == element_id {
                        return Err(wrong("related: an entry can't be related to itself"));
                    }
                    let why = Some(why.trim().to_owned());
                    parts.push(Body::ElementLink(ElementLink { element_id, other_id, why, proposed: true }));
                }
                for dream_id in dream_ids {
                    parts.push(Body::Occurrence(Occurrence { dream_id, element_id, proposed: true }));
                }
                for body in parts {
                    if !all.iter().chain(&new).any(|(_, b)| same(b, &body)) {
                        new.push((Uuid::now_v7(), body));
                    }
                }
                if new.is_empty() {
                    already_there += 1;
                    continue;
                }
                for (id, body) in new {
                    body.check().map_err(|m| wrong(&m))?;
                    last += 1;
                    store(&mut tx, user.id, &record(id, last, now, &body)).await?;
                    all.push((id, body));
                }
                proposed += 1;
                continue;
            }
        }
        if fresh.is_empty() {
            already_there += 1;
        }
        for body in fresh {
            body.check().map_err(|m| wrong(&m))?;
            // The same text sent twice, also on another day or after it was accepted.
            if all.iter().any(|(_, b)| same(b, &body)) {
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

fn same(a: &Body, b: &Body) -> bool {
    match (a, b) {
        (Body::Note(a), Body::Note(b)) => {
            let day = if a.kind == NoteKind::Summary { a.day } else { b.day };
            Note { day, proposed: b.proposed, ..a.clone() } == *b
        }
        // However it is explained, and from whichever side.
        (Body::ElementLink(a), Body::ElementLink(b)) => {
            [a.element_id, a.other_id] == [b.element_id, b.other_id]
                || [a.other_id, a.element_id] == [b.element_id, b.other_id]
        }
        (Body::Occurrence(a), Body::Occurrence(b)) => a.dream_id == b.dream_id && a.element_id == b.element_id,
        (a, b) => a == b,
    }
}

pub fn record(id: Uuid, revision: i64, now: chrono::DateTime<Utc>, body: &Body) -> Record {
    let (kind, body) = body.stored();
    Record { id, revision, created_at: now, changed_at: now, deleted_at: None, kind, body }
}
