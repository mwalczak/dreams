//! What the journal is made of, as the phone and the API exchange it. Everything is checked before it is stored, so a
//! phone never gets a record it can't read.
use chrono::{DateTime, NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use uuid::Uuid;

/// The longest text of one record, in bytes: a very long dream.
const MAX_TEXT: usize = 200_000;
const MAX_NAME: usize = 500;

macro_rules! words {
    ($($name:ident: $($word:ident),+;)+) => {$(
        #[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { $($word),+ }
    )+};
}

words! {
    EntryKind: Dream, NotRemembered;
    Recall: Clear, Fragment;
    NoteKind: Edited, Association, Interpretation, Reflection, Meaning, Title, Summary, Observation, Sighting, Alternative, Motto;
    Origin: Own, Archive, Reading, Agent;
    Phase: During, After, Awake;
    Intensity: Light, Clear, Strong;
    Mood: Heavy, Uneasy, Neutral, Calm, Light;
    ElementKind: Symbol, Person, Place, Archetype, Motif;
    RitualStatus: Suggested, Planned, Done;
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(tag = "kind", content = "body", rename_all = "snake_case")]
pub enum Body {
    Dream(Dream),
    Note(Note),
    Feeling(Feeling),
    CheckIn(CheckIn),
    Element(Element),
    Occurrence(Occurrence),
    Link(Link),
    Ritual(Ritual),
    Synchronicity(Synchronicity),
    Tie(Tie),
    Photo(Photo),
    Insight(Insight),
    ElementLink(ElementLink),
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Dream {
    pub kind: EntryKind,
    pub recall: Option<Recall>,
    pub day: NaiveDate,
    pub day_certain: bool,
    pub title: Option<String>,
    pub original: String,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Note {
    pub kind: NoteKind,
    pub dream_id: Option<Uuid>,
    pub element_id: Option<Uuid>,
    /// The ritual, the synchronicity or the insight it is about.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub about_id: Option<Uuid>,
    pub origin: Option<Origin>,
    pub day: NaiveDate,
    pub text: String,
    /// Waits for the user's decision; the same below.
    #[serde(default)]
    pub proposed: bool,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Feeling {
    pub dream_id: Option<Uuid>,
    pub check_in_id: Option<Uuid>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub about_id: Option<Uuid>,
    pub phase: Phase,
    pub name: String,
    pub intensity: Option<Intensity>,
    pub position: i32,
    #[serde(default)]
    pub proposed: bool,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct CheckIn {
    pub day: NaiveDate,
    pub mood: Option<Mood>,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Element {
    pub kind: ElementKind,
    pub name: String,
    /// A new entry of the atlas that a chat proposed, until the user accepts it or anything about it.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub proposed: bool,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Occurrence {
    pub dream_id: Uuid,
    pub element_id: Uuid,
    #[serde(default)]
    pub proposed: bool,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Link {
    pub dream_id: Uuid,
    pub other_id: Uuid,
    /// What connects them, in words.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub why: Option<String>,
    #[serde(default)]
    pub proposed: bool,
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Ritual {
    pub name: String,
    pub about: String,
    pub intention: String,
    pub status: RitualStatus,
    pub prepared: Option<NaiveDate>,
    pub performed: Option<NaiveDate>,
}

/// Something that came true, or seemed to: an experience with the day of a dream or a foreboding, and that of what happened later.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Synchronicity {
    pub title: Option<String>,
    pub text: String,
    pub foreseen: Option<NaiveDate>,
    pub happened: Option<NaiveDate>,
}

/// Something that the user understood about themselves, in their words.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Insight {
    pub text: String,
    /// What was going on then.
    pub context: String,
    /// When it came, which may be years ago.
    pub day: Option<NaiveDate>,
    pub day_certain: bool,
    /// `agent` when a chat wrote it down.
    pub origin: Option<Origin>,
    #[serde(default)]
    pub proposed: bool,
}

/// Connects a ritual, a synchronicity or an insight with a dream, an element or a ritual.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Tie {
    pub about_id: Uuid,
    pub other_id: Uuid,
}

/// Two elements of the atlas that belong together for the user.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct ElementLink {
    pub element_id: Uuid,
    pub other_id: Uuid,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub why: Option<String>,
    #[serde(default)]
    pub proposed: bool,
}

/// A picture of a ritual. What is in it goes apart (`routes/photos.rs`).
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Photo {
    pub about_id: Uuid,
}

impl Body {
    /// Its name and content, as they are stored.
    pub fn stored(&self) -> (String, Value) {
        let value = serde_json::to_value(self).expect("records serialize");
        (value["kind"].as_str().expect("a record has a kind").to_owned(), value["body"].clone())
    }

    pub fn check(&self) -> Result<(), String> {
        let (texts, name) = match self {
            Self::Dream(d) => ([&*d.original, ""], d.title.as_deref().unwrap_or_default()),
            // It becomes the title of its dream.
            Self::Note(n) if n.kind == NoteKind::Title => (["", ""], &*n.text),
            Self::Note(n) => ([&*n.text, ""], ""),
            Self::Feeling(f) => (["", ""], &*f.name),
            Self::Element(e) => (["", ""], &*e.name),
            Self::Link(l) => ([l.why.as_deref().unwrap_or_default(), ""], ""),
            Self::ElementLink(l) => ([l.why.as_deref().unwrap_or_default(), ""], ""),
            Self::Ritual(r) => ([&*r.about, &*r.intention], &*r.name),
            Self::Synchronicity(s) => ([&*s.text, ""], s.title.as_deref().unwrap_or_default()),
            Self::Insight(i) => ([&*i.text, &*i.context], ""),
            Self::CheckIn(_) | Self::Occurrence(_) | Self::Tie(_) | Self::Photo(_) => (["", ""], ""),
        };
        if texts.iter().any(|t| t.len() > MAX_TEXT) || name.len() > MAX_NAME {
            return Err("the text is too long".to_owned());
        }
        // Postgres can't keep it.
        if texts.iter().any(|t| t.contains('\0')) || name.contains('\0') {
            return Err("the text has a character that can't be stored".to_owned());
        }
        Ok(())
    }
}

/// A record as it is now on the server.
#[derive(Clone, PartialEq, Debug, Serialize, sqlx::FromRow)]
pub struct Record {
    pub id: Uuid,
    pub revision: i64,
    pub created_at: DateTime<Utc>,
    pub changed_at: DateTime<Utc>,
    pub deleted_at: Option<DateTime<Utc>>,
    /// The kind stays when it is deleted; the body is then `null`.
    pub kind: String,
    pub body: Value,
}
