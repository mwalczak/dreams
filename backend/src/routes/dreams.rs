//! Whole dreams proposed by a user's chat, one or many at once. They wait in a queue of their own (`dream_proposals`), and
//! only the user, signed in to the app, moves them to the journal or turns them down.
use std::collections::{BTreeMap, HashMap, HashSet};

use axum::extract::State;
use chrono::{DateTime, Days, NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sqlx::PgConnection;
use uuid::Uuid;

use super::{
    agent::{record, records},
    sync::{lock, store, unlock},
};
use crate::{
    AppState,
    alike::{Reason, Traits},
    auth::{Principal, SignedInUser},
    error::{ApiError, ApiResult},
    extract::{Json, Query},
    records::{
        Body, Dream, Element, ElementKind, EntryKind, Feeling, Intensity, Note, NoteKind, Occurrence, Origin, Phase,
        Recall, Record,
    },
};

/// The most dreams of one request.
const MAX_DREAMS: usize = 100;
pub const MAX_IMPORT: usize = 8 * 1024 * 1024;
/// The most dreams that can wait for one user.
const MAX_WAITING: usize = 5000;
/// The most notes, feelings or elements of one dream.
const MAX_PARTS: usize = 100;
const MAX_DECISIONS: usize = 200;
/// The most possible duplicates told about one dream.
const MAX_ALIKE: usize = 3;
const MAX_LABEL: usize = 200;

#[derive(Deserialize)]
pub struct Import {
    /// Checks everything and saves nothing.
    #[serde(default)]
    dry_run: bool,
    /// Read one by one, so that one with a mistake doesn't stop the others.
    dreams: Vec<Value>,
}

/// A dream with what belongs to it, as it waits in the queue.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Entry {
    kind: EntryKind,
    day: NaiveDate,
    day_certain: bool,
    #[serde(default)]
    title: Option<String>,
    /// The chat made the title up; the user sees that.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    title_by_agent: bool,
    #[serde(default)]
    recall: Option<Recall>,
    #[serde(default)]
    original: String,
    #[serde(default)]
    notes: Vec<EntryNote>,
    #[serde(default)]
    feelings: Vec<EntryFeeling>,
    #[serde(default)]
    elements: Vec<EntryElement>,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct EntryNote {
    kind: NoteKind,
    #[serde(default)]
    origin: Option<Origin>,
    /// When it was written; the day of the import when that isn't known.
    #[serde(default)]
    day: Option<NaiveDate>,
    text: String,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct EntryFeeling {
    phase: Phase,
    name: String,
    #[serde(default)]
    intensity: Option<Intensity>,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct EntryElement {
    kind: ElementKind,
    name: String,
}

impl Entry {
    /// Tidies what surrounds the original, which stays to the letter, and says all that is wrong.
    fn check(&mut self, today: NaiveDate) -> Vec<String> {
        let mut wrong = Vec::new();
        let first = NaiveDate::from_ymd_opt(1900, 1, 1).expect("a day");
        // It may be tomorrow already where the user is.
        let last = today + Days::new(1);
        let mut day = |field: &str, day: NaiveDate| {
            if day < first || day > last {
                wrong.push(format!("{field}: it is in the future or before 1900"));
            }
        };
        day("day", self.day);
        for (i, note) in self.notes.iter().enumerate() {
            if let Some(written) = note.day {
                day(&format!("notes[{i}].day"), written);
            }
        }
        self.title = self.title.take().map(|t| t.trim().to_owned()).filter(|t| !t.is_empty());
        let remembered = self.kind == EntryKind::Dream;
        if remembered && self.original.trim().is_empty() {
            wrong.push("original: a dream needs its text".to_owned());
        }
        if !remembered && (!self.original.is_empty() || self.title.is_some() || self.recall.is_some()) {
            wrong.push("kind: not_remembered has no original, title or recall".to_owned());
        }
        for (field, count) in
            [("notes", self.notes.len()), ("feelings", self.feelings.len()), ("elements", self.elements.len())]
        {
            if count > MAX_PARTS {
                wrong.push(format!("{field}: at most {MAX_PARTS}"));
            }
        }
        for (i, note) in self.notes.iter_mut().enumerate() {
            note.text = note.text.trim().to_owned();
            if note.text.is_empty() {
                wrong.push(format!("notes[{i}].text: it is empty"));
            }
            match (note.kind, note.origin) {
                (NoteKind::Meaning, _) => {
                    wrong.push(format!("notes[{i}].kind: meaning belongs to a symbol, not to a dream"));
                }
                (
                    NoteKind::Title
                    | NoteKind::Summary
                    | NoteKind::Observation
                    | NoteKind::Sighting
                    | NoteKind::Alternative,
                    _,
                ) => wrong.push(format!("notes[{i}].kind: a new dream can't have it")),
                (NoteKind::Interpretation, None) => wrong
                    .push(format!("notes[{i}].origin: an interpretation needs `own`, `archive`, `reading` or `agent`")),
                (NoteKind::Edited, None) => note.origin = Some(Origin::Agent),
                (NoteKind::Association | NoteKind::Reflection, Some(_)) => {
                    wrong.push(format!("notes[{i}].origin: only an interpretation or an edited version has it"));
                }
                _ => {}
            }
            if !remembered && note.kind != NoteKind::Reflection {
                wrong.push(format!("notes[{i}].kind: not_remembered can have only a reflection"));
            }
        }
        for (i, feeling) in self.feelings.iter_mut().enumerate() {
            feeling.name = feeling.name.trim().to_lowercase();
            if feeling.name.is_empty() {
                wrong.push(format!("feelings[{i}].name: it is empty"));
            }
            if feeling.phase == Phase::Awake || (!remembered && feeling.phase == Phase::During) {
                wrong.push(format!(
                    "feelings[{i}].phase: a dream has `during` and `after`, not_remembered only `after`"
                ));
            }
        }
        for (i, element) in self.elements.iter_mut().enumerate() {
            element.name = element.name.trim().to_owned();
            if element.name.is_empty() {
                wrong.push(format!("elements[{i}].name: it is empty"));
            }
        }
        if !remembered && !self.elements.is_empty() {
            wrong.push("elements: not_remembered has none".to_owned());
        }
        // The same thing named twice is one.
        let mut seen = HashSet::new();
        self.feelings.retain(|f| seen.insert((f.phase as u8, f.name.clone())));
        let mut seen = HashSet::new();
        self.elements.retain(|e| seen.insert(name_of(e.kind, &e.name)));
        // The limits of what a phone can get.
        let id = Uuid::nil();
        for (field, bodies) in [
            ("original or title", vec![self.dream()]),
            ("notes", self.notes.iter().map(|n| n.body(id, today)).collect()),
            ("feelings", self.feelings.iter().map(|f| f.body(id, 0)).collect()),
            ("elements", self.elements.iter().map(EntryElement::body).collect()),
        ] {
            wrong.extend(bodies.iter().filter_map(|b| b.check().err()).map(|m| format!("{field}: {m}")));
        }
        wrong
    }

    fn dream(&self) -> Body {
        Body::Dream(Dream {
            kind: self.kind,
            recall: self.recall,
            day: self.day,
            day_certain: self.day_certain,
            title: self.title.clone(),
            original: self.original.clone(),
        })
    }

    fn traits(&self) -> Traits {
        Traits::new(self.day, &self.original)
    }
}

impl EntryNote {
    fn body(&self, dream_id: Uuid, today: NaiveDate) -> Body {
        Body::Note(Note {
            kind: self.kind,
            dream_id: Some(dream_id),
            element_id: None,
            about_id: None,
            origin: self.origin,
            day: self.day.unwrap_or(today),
            text: self.text.clone(),
            proposed: false,
        })
    }
}

impl EntryFeeling {
    fn body(&self, dream_id: Uuid, position: i32) -> Body {
        Body::Feeling(Feeling {
            dream_id: Some(dream_id),
            check_in_id: None,
            about_id: None,
            phase: self.phase,
            name: self.name.clone(),
            intensity: self.intensity,
            position,
            proposed: false,
        })
    }
}

impl EntryElement {
    fn body(&self) -> Body {
        Body::Element(Element { kind: self.kind, name: self.name.clone(), proposed: false })
    }
}

/// What makes two elements the same one.
fn name_of(kind: ElementKind, name: &str) -> (u8, String) {
    (kind as u8, name.to_lowercase())
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(type_name = "text", rename_all = "snake_case")]
pub enum Status {
    Waiting,
    Accepted,
    Rejected,
}

#[derive(sqlx::FromRow)]
struct Row {
    id: Uuid,
    source: String,
    external_id: String,
    status: Status,
    entry: Option<sqlx::types::Json<Entry>>,
    dream_id: Option<Uuid>,
    proposed_at: DateTime<Utc>,
    decided_at: Option<DateTime<Utc>>,
}

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
enum Place {
    /// In the journal; `id` is the dream's.
    Journal,
    /// Waiting in the queue; `id` is the proposal's.
    Queue,
    /// Earlier in the same request; it has no `id` yet.
    Request,
}

#[derive(Clone, Serialize)]
struct Alike {
    place: Place,
    id: Option<Uuid>,
    /// Of a proposal.
    external_id: Option<String>,
    day: NaiveDate,
    title: Option<String>,
    reason: Reason,
}

/// An entry that others are compared with.
struct Known {
    place: Place,
    id: Option<Uuid>,
    external_id: Option<String>,
    day: NaiveDate,
    title: Option<String>,
    traits: Traits,
}

impl Known {
    fn proposed(place: Place, id: Option<Uuid>, external_id: &str, entry: &Entry) -> Self {
        Self {
            place,
            id,
            external_id: Some(external_id.to_owned()),
            day: entry.day,
            title: entry.title.clone(),
            traits: entry.traits(),
        }
    }
}

fn alike<'a>(entry: &Traits, known: impl Iterator<Item = &'a Known>) -> Vec<Alike> {
    known
        .filter_map(|k| {
            entry.like(&k.traits).map(|reason| Alike {
                place: k.place,
                id: k.id,
                external_id: k.external_id.clone(),
                day: k.day,
                title: k.title.clone(),
                reason,
            })
        })
        .take(MAX_ALIKE)
        .collect()
}

/// The dreams of the journal and those waiting.
async fn known(db: &mut PgConnection, user: Uuid) -> sqlx::Result<Vec<Known>> {
    let dreams: Vec<(Uuid, Value)> = sqlx::query_as(
        "SELECT id, body FROM records WHERE user_id = $1 AND kind = 'dream' AND deleted_at IS NULL ORDER BY revision",
    )
    .bind(user)
    .fetch_all(&mut *db)
    .await?;
    let waiting: Vec<Row> =
        sqlx::query_as("SELECT * FROM dream_proposals WHERE user_id = $1 AND status = 'waiting' ORDER BY id")
            .bind(user)
            .fetch_all(db)
            .await?;
    let dreams = dreams.into_iter().filter_map(|(id, body)| {
        let dream: Dream = serde_json::from_value(body).ok()?;
        let traits = Traits::new(dream.day, &dream.original);
        Some(Known {
            place: Place::Journal,
            id: Some(id),
            external_id: None,
            day: dream.day,
            title: dream.title,
            traits,
        })
    });
    let waiting = waiting
        .iter()
        .filter_map(|r| r.entry.as_ref().map(|entry| Known::proposed(Place::Queue, Some(r.id), &r.external_id, entry)));
    Ok(dreams.chain(waiting).collect())
}

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
enum Outcome {
    /// It waits for the user; in a dry run, it would.
    Proposed,
    /// Sent before, whatever became of it. Nothing was changed.
    AlreadyThere,
    /// Has mistakes and was not saved.
    Invalid,
}

#[derive(Serialize)]
struct Answer {
    /// Its place in the request, from 0.
    index: usize,
    source: Option<String>,
    external_id: Option<String>,
    outcome: Outcome,
    /// Of the proposal; `null` in a dry run of a new one.
    id: Option<Uuid>,
    /// What became of one that was there already.
    #[serde(skip_serializing_if = "Option::is_none")]
    status: Option<Status>,
    /// Whether one that still waits says the same as this one.
    #[serde(skip_serializing_if = "Option::is_none")]
    same_content: Option<bool>,
    errors: Vec<String>,
    possible_duplicates: Vec<Alike>,
    /// In a dry run: what the user would get to see.
    #[serde(skip_serializing_if = "Option::is_none")]
    preview: Option<Entry>,
}

#[derive(Default, Serialize)]
struct Summary {
    received: usize,
    proposed: usize,
    already_there: usize,
    invalid: usize,
    /// How many of the proposed ones look like another entry.
    with_possible_duplicates: usize,
}

#[derive(Serialize)]
pub struct Imported {
    dry_run: bool,
    summary: Summary,
    results: Vec<Answer>,
}

/// Puts dreams in the queue. Those with mistakes are left out and told about, and those sent before stay as they were, so
/// the same request can be sent again safely.
pub async fn propose(
    State(state): State<AppState>,
    user: Principal,
    Json(import): Json<Import>,
) -> ApiResult<Json<Imported>> {
    if import.dreams.is_empty() || import.dreams.len() > MAX_DREAMS {
        return Err(ApiError::BadRequest(format!("dreams: from 1 to {MAX_DREAMS} at once")));
    }
    let today = Utc::now().date_naive();
    let mut tx = state.db.begin().await?;
    lock(&mut tx, user.id).await?;
    let mut known = known(&mut tx, user.id).await?;
    let mut waiting = known.iter().filter(|k| k.place == Place::Queue).count();
    let mut sent = HashSet::new();
    let mut summary = Summary { received: import.dreams.len(), ..Summary::default() };
    let mut results = Vec::new();
    for (index, value) in import.dreams.into_iter().enumerate() {
        let label = |field: &str| value[field].as_str().map(|s| s.trim().to_owned());
        let mut answer = Answer {
            index,
            source: label("source"),
            external_id: label("external_id"),
            outcome: Outcome::Invalid,
            id: None,
            status: None,
            same_content: None,
            errors: Vec::new(),
            possible_duplicates: Vec::new(),
            preview: None,
        };
        match read(value, today) {
            Err(errors) => answer.errors = errors,
            Ok((source, external_id, entry)) => {
                if !sent.insert((source.clone(), external_id.clone())) {
                    answer.errors.push("external_id: it is twice in this request".to_owned());
                } else if let Some(row) = find(&mut tx, user.id, &source, &external_id).await? {
                    answer.outcome = Outcome::AlreadyThere;
                    answer.id = Some(row.id);
                    answer.status = Some(row.status);
                    answer.same_content = row.entry.map(|there| there.0 == entry);
                } else if waiting >= MAX_WAITING {
                    answer
                        .errors
                        .push(format!("{MAX_WAITING} dreams are waiting already; the user has to decide first"));
                } else {
                    answer.outcome = Outcome::Proposed;
                    answer.possible_duplicates = alike(&entry.traits(), known.iter());
                    waiting += 1;
                    if !import.dry_run {
                        let id = Uuid::now_v7();
                        sqlx::query(
                            "INSERT INTO dream_proposals (user_id, id, source, external_id, entry)
                             VALUES ($1, $2, $3, $4, $5)",
                        )
                        .bind(user.id)
                        .bind(id)
                        .bind(&source)
                        .bind(&external_id)
                        .bind(sqlx::types::Json(&entry))
                        .execute(&mut *tx)
                        .await?;
                        answer.id = Some(id);
                    }
                    known.push(Known::proposed(Place::Request, answer.id, &external_id, &entry));
                }
                answer.preview = import.dry_run.then_some(entry);
            }
        }
        match answer.outcome {
            Outcome::Proposed => summary.proposed += 1,
            Outcome::AlreadyThere => summary.already_there += 1,
            Outcome::Invalid => summary.invalid += 1,
        }
        summary.with_possible_duplicates += usize::from(!answer.possible_duplicates.is_empty());
        results.push(answer);
    }
    tx.commit().await?;
    Ok(Json(Imported { dry_run: import.dry_run, summary, results }))
}

/// The source, the id there and the entry itself, or what is wrong.
fn read(mut value: Value, today: NaiveDate) -> Result<(String, String, Entry), Vec<String>> {
    let Some(fields) = value.as_object_mut() else { return Err(vec!["it is not an object".to_owned()]) };
    let mut labels = ["source", "external_id"].map(|field| match fields.remove(field) {
        Some(Value::String(text)) => text,
        _ => String::new(),
    });
    let mut entry: Entry = serde_json::from_value(value).map_err(|e| vec![e.to_string()])?;
    let mut wrong = Vec::new();
    for (field, label) in ["source", "external_id"].iter().zip(&mut labels) {
        *label = label.trim().to_owned();
        if label.is_empty() || label.chars().count() > MAX_LABEL || label.contains('\0') {
            wrong.push(format!("{field}: it needs a text of 1 to {MAX_LABEL} characters"));
        }
    }
    let [source, external_id] = labels;
    wrong.extend(entry.check(today));
    if wrong.is_empty() { Ok((source, external_id, entry)) } else { Err(wrong) }
}

async fn find(db: &mut PgConnection, user: Uuid, source: &str, external_id: &str) -> sqlx::Result<Option<Row>> {
    sqlx::query_as("SELECT * FROM dream_proposals WHERE user_id = $1 AND source = $2 AND external_id = $3")
        .bind(user)
        .bind(source)
        .bind(external_id)
        .fetch_optional(db)
        .await
}

#[derive(Deserialize)]
pub struct Which {
    /// `waiting` when not given.
    status: Option<Status>,
    source: Option<String>,
    /// The `id` of the last one of the page before.
    after: Option<Uuid>,
    /// 1 to 100, 50 when not given.
    limit: Option<i64>,
}

#[derive(Serialize)]
struct Item {
    id: Uuid,
    source: String,
    external_id: String,
    status: Status,
    proposed_at: DateTime<Utc>,
    decided_at: Option<DateTime<Utc>>,
    /// The dream that an accepted one became.
    dream_id: Option<Uuid>,
    /// `null` once decided.
    entry: Option<Entry>,
    possible_duplicates: Vec<Alike>,
}

#[derive(Serialize)]
pub struct Page {
    items: Vec<Item>,
    more: bool,
}

/// The queue, or what was decided, in the order of proposing.
pub async fn list(State(state): State<AppState>, user: Principal, Query(which): Query<Which>) -> ApiResult<Json<Page>> {
    let limit = which.limit.unwrap_or(50).clamp(1, 100);
    let status = which.status.unwrap_or(Status::Waiting);
    let mut db = state.db.acquire().await?;
    let mut rows: Vec<Row> = sqlx::query_as(
        "SELECT * FROM dream_proposals
         WHERE user_id = $1 AND status = $2 AND ($3::text IS NULL OR source = $3) AND ($4::uuid IS NULL OR id > $4)
         ORDER BY id LIMIT $5",
    )
    .bind(user.id)
    .bind(status)
    .bind(which.source)
    .bind(which.after)
    .bind(limit + 1)
    .fetch_all(&mut *db)
    .await?;
    let more = rows.len() > limit as usize;
    rows.truncate(limit as usize);
    // Compared again each time, as the journal changes in the meantime.
    let known = if status == Status::Waiting && !rows.is_empty() { known(&mut db, user.id).await? } else { Vec::new() };
    let items = rows.into_iter().map(|r| {
        let entry = r.entry.map(|e| e.0);
        let others = known.iter().filter(|k| k.id != Some(r.id));
        Item {
            possible_duplicates: entry.as_ref().map(|e| alike(&e.traits(), others)).unwrap_or_default(),
            id: r.id,
            source: r.source,
            external_id: r.external_id,
            status: r.status,
            proposed_at: r.proposed_at,
            decided_at: r.decided_at,
            dream_id: r.dream_id,
            entry,
        }
    });
    Ok(Json(Page { items: items.collect(), more }))
}

#[derive(Default, Serialize)]
struct Counts {
    waiting: i64,
    accepted: i64,
    rejected: i64,
}

#[derive(Serialize)]
pub struct Report {
    total: Counts,
    sources: BTreeMap<String, Counts>,
}

/// How an import stands, over all its parts.
pub async fn report(State(state): State<AppState>, user: Principal) -> ApiResult<Json<Report>> {
    let rows: Vec<(String, Status, i64)> =
        sqlx::query_as("SELECT source, status, count(*) FROM dream_proposals WHERE user_id = $1 GROUP BY 1, 2")
            .bind(user.id)
            .fetch_all(&state.db)
            .await?;
    let mut report = Report { total: Counts::default(), sources: BTreeMap::new() };
    for (source, status, count) in rows {
        for counts in [&mut report.total, report.sources.entry(source).or_default()] {
            match status {
                Status::Waiting => counts.waiting += count,
                Status::Accepted => counts.accepted += count,
                Status::Rejected => counts.rejected += count,
            }
        }
    }
    Ok(Json(report))
}

#[derive(Deserialize)]
pub struct Decisions {
    #[serde(default)]
    accept: Vec<Accept>,
    #[serde(default)]
    reject: Vec<Uuid>,
}

#[derive(Deserialize)]
struct Accept {
    id: Uuid,
    /// Parts the user doesn't want, by their place in the lists of the entry.
    #[serde(default)]
    without: Without,
    #[serde(default)]
    edited: Edited,
}

/// What the user changed before accepting, by the same places. The original isn't there: it is the user's own text.
#[derive(Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Edited {
    /// An empty one takes the title away.
    title: Option<String>,
    notes: HashMap<usize, String>,
    feelings: HashMap<usize, String>,
    elements: HashMap<usize, String>,
}

impl Edited {
    fn apply(self, entry: &mut Entry) -> Result<(), &'static str> {
        fn put(
            new: HashMap<usize, String>,
            mut at: impl FnMut(usize, String) -> Option<()>,
        ) -> Result<(), &'static str> {
            for (i, text) in new {
                let text = text.trim();
                if text.is_empty() {
                    return Err("an edited part is empty");
                }
                at(i, text.to_owned()).ok_or("there is no such part to edit")?;
            }
            Ok(())
        }
        if let Some(title) = self.title {
            entry.title = Some(title.trim().to_owned()).filter(|t| !t.is_empty() && entry.kind == EntryKind::Dream);
        }
        put(self.notes, |i, text| entry.notes.get_mut(i).map(|n| n.text = text))?;
        put(self.feelings, |i, name| entry.feelings.get_mut(i).map(|f| f.name = name.to_lowercase()))?;
        put(self.elements, |i, name| entry.elements.get_mut(i).map(|e| e.name = name))
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Without {
    notes: HashSet<usize>,
    feelings: HashSet<usize>,
    elements: HashSet<usize>,
}

#[derive(Serialize)]
struct AcceptedDream {
    id: Uuid,
    dream_id: Option<Uuid>,
}

#[derive(Serialize)]
pub struct Decided {
    accepted: Vec<AcceptedDream>,
    rejected: Vec<Uuid>,
    /// Decided otherwise before, which stays.
    decided_before: Vec<Uuid>,
}

/// The user's decisions. An accepted dream becomes a part of the journal, with the rest of its entry; phones get it with their
/// next synchronization. Takes all or, on a mistake, none.
pub async fn decide(
    State(state): State<AppState>,
    user: SignedInUser,
    Json(decisions): Json<Decisions>,
) -> ApiResult<Json<Decided>> {
    let count = decisions.accept.len() + decisions.reject.len();
    if count > MAX_DECISIONS {
        return Err(ApiError::BadRequest(format!("at most {MAX_DECISIONS} decisions at once")));
    }
    let mut once = HashSet::new();
    if !decisions.accept.iter().map(|a| a.id).chain(decisions.reject.iter().copied()).all(|id| once.insert(id)) {
        return Err(ApiError::BadRequest("a proposal is there twice".to_owned()));
    }
    let mut tx = state.db.begin().await?;
    let mut last = lock(&mut tx, user.id).await?;
    let rows: Vec<Row> = sqlx::query_as("SELECT * FROM dream_proposals WHERE user_id = $1 AND id = ANY($2)")
        .bind(user.id)
        .bind(once.iter().copied().collect::<Vec<_>>())
        .fetch_all(&mut *tx)
        .await?;
    let mut rows: HashMap<Uuid, Row> = rows.into_iter().map(|r| (r.id, r)).collect();
    if rows.len() != count {
        return Err(ApiError::NotFound("there is no such proposal".to_owned()));
    }
    let mut elements = elements(&mut tx, user.id).await?;
    let mut decided = Decided { accepted: Vec::new(), rejected: Vec::new(), decided_before: Vec::new() };
    for Accept { id, without, edited } in decisions.accept {
        let row = rows.remove(&id).expect("each is there once");
        let dream_id = match (row.status, row.entry) {
            (Status::Waiting, Some(sqlx::types::Json(mut entry))) => {
                edited.apply(&mut entry).map_err(|m| ApiError::BadRequest(m.to_owned()))?;
                let dream_id = Uuid::now_v7();
                let records = written(&entry, &without, dream_id, &mut last, &mut elements);
                for record in records.map_err(ApiError::BadRequest)? {
                    store(&mut tx, user.id, &record).await?;
                }
                close(&mut tx, user.id, id, Status::Accepted, Some(dream_id)).await?;
                Some(dream_id)
            }
            // Asked again after an answer that never arrived.
            (Status::Accepted, _) => row.dream_id,
            _ => {
                decided.decided_before.push(id);
                continue;
            }
        };
        decided.accepted.push(AcceptedDream { id, dream_id });
    }
    for id in decisions.reject {
        match rows[&id].status {
            Status::Accepted => {
                decided.decided_before.push(id);
                continue;
            }
            Status::Waiting => close(&mut tx, user.id, id, Status::Rejected, None).await?,
            Status::Rejected => {}
        }
        decided.rejected.push(id);
    }
    unlock(&mut tx, user.id, last).await?;
    tx.commit().await?;
    Ok(Json(decided))
}

/// Ends a proposal. Its content goes: what was accepted is in the journal, and what was not should not stay.
async fn close(
    db: &mut PgConnection,
    user: Uuid,
    id: Uuid,
    status: Status,
    dream_id: Option<Uuid>,
) -> sqlx::Result<()> {
    sqlx::query(
        "UPDATE dream_proposals SET status = $3, dream_id = $4, entry = NULL, decided_at = now()
         WHERE user_id = $1 AND id = $2",
    )
    .bind(user)
    .bind(id)
    .bind(status)
    .bind(dream_id)
    .execute(db)
    .await?;
    Ok(())
}

type Elements = HashMap<(u8, String), Uuid>;

/// The elements of the journal by their names, to use again.
async fn elements(db: &mut PgConnection, user: Uuid) -> sqlx::Result<Elements> {
    let mut elements = Elements::new();
    for record in records(db, user).await?.into_iter().filter(|r| r.kind == "element") {
        if let Ok(element) = serde_json::from_value::<Element>(record.body) {
            elements.entry(name_of(element.kind, &element.name)).or_insert(record.id);
        }
    }
    Ok(elements)
}

/// The records that an entry becomes. All are new; nothing in the journal is changed.
fn written(
    entry: &Entry,
    without: &Without,
    dream_id: Uuid,
    last: &mut i64,
    elements: &mut Elements,
) -> Result<Vec<Record>, String> {
    fn wanted<'a, T>(parts: &'a [T], without: &'a HashSet<usize>) -> impl Iterator<Item = &'a T> {
        parts.iter().enumerate().filter(|(i, _)| !without.contains(i)).map(|(_, part)| part)
    }
    let now = Utc::now();
    let mut bodies = vec![(dream_id, entry.dream())];
    for note in wanted(&entry.notes, &without.notes) {
        bodies.push((Uuid::now_v7(), note.body(dream_id, now.date_naive())));
    }
    // Two can have the same name once the user has changed one.
    let mut seen = HashSet::new();
    let feelings = wanted(&entry.feelings, &without.feelings).filter(|f| seen.insert((f.phase as u8, &f.name)));
    for (position, feeling) in feelings.enumerate() {
        bodies.push((Uuid::now_v7(), feeling.body(dream_id, position as i32)));
    }
    let mut used = HashSet::new();
    for element in wanted(&entry.elements, &without.elements) {
        let element_id = *elements.entry(name_of(element.kind, &element.name)).or_insert_with(|| {
            let id = Uuid::now_v7();
            bodies.push((id, element.body()));
            id
        });
        if used.insert(element_id) {
            bodies.push((Uuid::now_v7(), Body::Occurrence(Occurrence { dream_id, element_id, proposed: false })));
        }
    }
    let next = |(id, body): (Uuid, Body)| {
        *last += 1;
        record(id, *last, now, &body)
    };
    bodies.iter().try_for_each(|(_, body)| body.check())?;
    Ok(bodies.into_iter().map(next).collect())
}
