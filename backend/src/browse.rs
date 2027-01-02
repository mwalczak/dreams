//! Reading the journal in parts small enough for a chat: what is in it, a search, and chosen dreams whole.
use std::collections::{BTreeMap, HashMap, HashSet};

use chrono::NaiveDate;
use serde::{Deserialize, Serialize};
use serde_json::json;
use uuid::Uuid;

use crate::records::{
    Body, CheckIn, Dream, Element, ElementKind, ElementLink, EntryKind, Feeling, Insight, Intensity, Link, Mood, Note,
    NoteKind, Origin, Phase, Record, Ritual, Synchronicity,
};

/// The most dreams to read at once.
pub const MAX_READ: usize = 20;
/// Whole dreams are given up to about this many bytes; the rest has to be asked for again.
const MAX_ANSWER: usize = 80_000;
const BEGINNING: usize = 200;

/// A user's journal, put together from its records.
#[derive(Default)]
pub struct Journal {
    /// By day, the newest first.
    dreams: Vec<(Uuid, Dream)>,
    notes: Vec<Note>,
    feelings: Vec<Feeling>,
    check_ins: Vec<(Uuid, CheckIn)>,
    elements: HashMap<Uuid, Element>,
    /// Which element is in which dream, and whether it is only proposed.
    occurrences: Vec<(Uuid, Uuid, bool)>,
    links: Vec<Link>,
    element_links: Vec<ElementLink>,
    /// By their last day, the newest first, and those without a day at the end.
    entries: Vec<(Uuid, Entry)>,
    /// What an entry is connected with.
    ties: Vec<(Uuid, Uuid)>,
    /// Each with what it is a picture of.
    photos: Vec<(Uuid, Uuid)>,
}

impl Journal {
    pub fn new(records: Vec<Record>) -> Self {
        let mut journal = Self::default();
        for Record { id, kind, body, .. } in records {
            match serde_json::from_value(json!({ "kind": kind, "body": body })) {
                Ok(Body::Dream(dream)) => journal.dreams.push((id, dream)),
                Ok(Body::Note(note)) => journal.notes.push(note),
                Ok(Body::Feeling(feeling)) => journal.feelings.push(feeling),
                Ok(Body::CheckIn(check_in)) => journal.check_ins.push((id, check_in)),
                Ok(Body::Element(element)) => {
                    journal.elements.insert(id, element);
                }
                Ok(Body::Occurrence(o)) => journal.occurrences.push((o.dream_id, o.element_id, o.proposed)),
                // Only those the user has accepted.
                Ok(Body::Link(link)) if link.proposed => {}
                Ok(Body::Link(link)) => journal.links.push(link),
                Ok(Body::ElementLink(link)) => journal.element_links.push(link),
                Ok(Body::Insight(insight)) => journal.entries.push((id, Entry::Insight(insight))),
                Ok(Body::Tie(tie)) => journal.ties.push((tie.about_id, tie.other_id)),
                Ok(Body::Ritual(ritual)) => journal.entries.push((id, Entry::Ritual(ritual))),
                Ok(Body::Synchronicity(s)) => journal.entries.push((id, Entry::Synchronicity(s))),
                Ok(Body::Photo(photo)) => journal.photos.push((id, photo.about_id)),
                // Records are checked when they come, so there are none.
                Err(_) => {}
            }
        }
        journal.dreams.sort_by_key(|(id, dream)| std::cmp::Reverse((dream.day, *id)));
        journal.check_ins.sort_by_key(|(_, check_in)| check_in.day);
        journal.feelings.sort_by_key(|f| f.position);
        journal.entries.sort_by_key(|(id, entry)| std::cmp::Reverse((entry.days().into_iter().max(), *id)));
        journal
    }

    fn notes_of(&self, dream: Uuid) -> impl Iterator<Item = &Note> {
        self.notes.iter().filter(move |n| n.dream_id == Some(dream))
    }

    fn feelings_of(&self, dream: Uuid) -> impl Iterator<Item = &Feeling> {
        self.feelings.iter().filter(move |f| f.dream_id == Some(dream))
    }

    /// The elements of a dream, each with whether it is only proposed.
    fn elements_of(&self, dream: Uuid) -> impl Iterator<Item = (&Element, bool)> {
        self.occurrences
            .iter()
            .filter(move |(of, _, _)| *of == dream)
            .filter_map(|(_, element, proposed)| self.elements.get(element).map(|e| (e, *proposed)))
    }

    /// What the user wrote apart from dreams, with all that belongs to it.
    fn entries(&self) -> impl Iterator<Item = EntryRead<'_>> {
        self.entries.iter().map(|(id, entry)| EntryRead {
            id: *id,
            entry,
            notes: self.notes.iter().filter(|n| n.about_id == Some(*id)).map(NoteRead::new).collect(),
            feelings: self.feelings.iter().filter(|f| f.about_id == Some(*id)).map(FeelingRead::new).collect(),
            connected: self
                .ties
                .iter()
                .filter_map(|(about, other)| match id {
                    _ if about == id => self.connected(*other),
                    _ if other == id => self.connected(*about),
                    _ => None,
                })
                .collect(),
            photos: self.photos.iter().filter(|(_, about)| about == id).map(|(photo, _)| *photo).collect(),
        })
    }

    fn connected(&self, id: Uuid) -> Option<Connected<'_>> {
        if let Some((_, dream)) = self.dreams.iter().find(|(of, _)| *of == id) {
            return Some(Connected { id, kind: "dream", name: dream.title.as_deref() });
        }
        if let Some(element) = self.elements.get(&id) {
            return Some(Connected { id, kind: "element", name: Some(&element.name) });
        }
        self.entries.iter().find(|(of, _)| *of == id).map(|(_, entry)| match entry {
            Entry::Insight(_) => Connected { id, kind: "insight", name: None },
            Entry::Ritual(ritual) => Connected { id, kind: "ritual", name: Some(&ritual.name) },
            Entry::Synchronicity(s) => Connected { id, kind: "synchronicity", name: s.title.as_deref() },
        })
    }

    /// Elements that are in the journal only for a proposal, as in the app (`Everything.journal`).
    fn waiting_elements(&self) -> HashSet<Uuid> {
        let links = self.element_links.iter().filter(|l| !l.proposed).flat_map(|l| [l.element_id, l.other_id]);
        let notes = self.notes.iter().filter(|n| !n.proposed).filter_map(|n| n.element_id);
        let dreams = self.occurrences.iter().filter(|(_, _, proposed)| !proposed).map(|(_, element, _)| *element);
        let own: HashSet<Uuid> =
            dreams.chain(notes).chain(links).chain(self.ties.iter().map(|(_, other)| *other)).collect();
        let proposed = self.elements.iter().filter(|(_, e)| e.proposed).map(|(id, _)| *id);
        let seen = self.occurrences.iter().filter(|(_, _, proposed)| *proposed).map(|(_, element, _)| *element);
        proposed.chain(seen).filter(|element| !own.contains(element)).collect()
    }

    /// Without what only waits for the user's decision, as in the app.
    pub fn overview(&self) -> Overview<'_> {
        let mut days = self.dreams.iter().map(|(_, d)| d.day);
        let mut in_dreams: HashMap<Uuid, HashSet<Uuid>> = HashMap::new();
        for (dream, element, proposed) in &self.occurrences {
            if !proposed {
                in_dreams.entry(*element).or_default().insert(*dream);
            }
        }
        let waiting = self.waiting_elements();
        let mut elements: Vec<ElementSeen> = self
            .elements
            .iter()
            .filter(|(id, _)| !waiting.contains(id))
            .map(|(id, element)| {
                let notes = |kind| {
                    self.notes
                        .iter()
                        .filter(move |n| n.kind == kind && n.element_id == Some(*id) && !n.proposed)
                        .map(|n| &*n.text)
                };
                let related = self.element_links.iter().filter(|l| !l.proposed).filter_map(|link| {
                    let other = match id {
                        _ if link.element_id == *id => link.other_id,
                        _ if link.other_id == *id => link.element_id,
                        _ => return None,
                    };
                    let other = self.elements.get(&other)?;
                    Some(RelatedSeen { kind: other.kind, name: &other.name, why: link.why.as_deref() })
                });
                ElementSeen {
                    kind: element.kind,
                    name: &element.name,
                    dreams: in_dreams.get(id).map_or(0, HashSet::len),
                    meaning: notes(NoteKind::Meaning).collect(),
                    associations: notes(NoteKind::Association).collect(),
                    motto: notes(NoteKind::Motto).next_back(),
                    hypotheses: notes(NoteKind::Interpretation).collect(),
                    related: related.collect(),
                }
            })
            .collect();
        elements.sort_by_key(|e| (std::cmp::Reverse(e.dreams), e.name));
        let mut feelings: BTreeMap<&str, HashSet<Uuid>> = BTreeMap::new();
        for feeling in self.feelings.iter().filter(|f| !f.proposed) {
            if let Some(dream) = feeling.dream_id {
                feelings.entry(&feeling.name).or_default().insert(dream);
            }
        }
        let mut feelings: Vec<_> =
            feelings.into_iter().map(|(name, dreams)| FeelingSeen { name, dreams: dreams.len() }).collect();
        feelings.sort_by_key(|f| (std::cmp::Reverse(f.dreams), f.name));
        let last_day = days.next();
        Overview {
            dreams: self.dreams.iter().filter(|(_, d)| d.kind == EntryKind::Dream).count(),
            nights_not_remembered: self.dreams.iter().filter(|(_, d)| d.kind == EntryKind::NotRemembered).count(),
            first_day: days.next_back().or(last_day),
            last_day,
            elements,
            feelings,
            insights: self.entries.iter().filter(|(_, e)| matches!(e, Entry::Insight(i) if !i.proposed)).count(),
            rituals: self.entries.iter().filter(|(_, e)| matches!(e, Entry::Ritual(_))).count(),
            synchronicities: self.entries.iter().filter(|(_, e)| matches!(e, Entry::Synchronicity(_))).count(),
        }
    }

    pub fn search(&self, search: &Search) -> Found<'_> {
        let words: Vec<String> =
            fold(search.query.as_deref().unwrap_or_default()).split_whitespace().map(str::to_owned).collect();
        let (element, feeling) = (search.element.as_deref().map(fold), search.feeling.as_deref().map(fold));
        let matches = |id: Uuid, dream: &Dream| {
            if search.from.is_some_and(|from| dream.day < from) || search.to.is_some_and(|to| dream.day > to) {
                return false;
            }
            let elements: Vec<String> =
                self.elements_of(id).filter(|(_, proposed)| !proposed).map(|(e, _)| fold(&e.name)).collect();
            let feelings: Vec<String> = self.feelings_of(id).filter(|f| !f.proposed).map(|f| fold(&f.name)).collect();
            if element.as_ref().is_some_and(|e| !elements.contains(e))
                || feeling.as_ref().is_some_and(|f| !feelings.contains(f))
            {
                return false;
            }
            if words.is_empty() {
                return true;
            }
            let mut text = fold(dream.title.as_deref().unwrap_or_default());
            let parts = std::iter::once(fold(&dream.original))
                .chain(self.notes_of(id).filter(|n| !n.proposed).map(|n| fold(&n.text)))
                .chain(elements)
                .chain(feelings);
            for part in parts {
                text.push('\n');
                text.push_str(&part);
            }
            words.iter().all(|word| text.contains(word))
        };
        let found: Vec<_> = self.dreams.iter().filter(|(id, dream)| matches(*id, dream)).collect();
        let (offset, limit) = (search.offset.unwrap_or(0), search.limit.unwrap_or(30).clamp(1, 100));
        let dreams = found.iter().skip(offset).take(limit).map(|(id, dream)| Short {
            id: *id,
            kind: dream.kind,
            day: dream.day,
            day_certain: dream.day_certain,
            title: dream.title.as_deref(),
            beginning: dream.original.chars().take(BEGINNING).collect(),
            elements: self.elements_of(*id).filter(|(_, proposed)| !proposed).map(|(e, _)| &*e.name).collect(),
            feelings: self.feelings_of(*id).filter(|f| !f.proposed).map(|f| &*f.name).collect(),
        });
        Found { total: found.len(), dreams: dreams.collect(), more: found.len() > offset.saturating_add(limit) }
    }

    pub fn read(&self, ids: &[Uuid]) -> Whole<'_> {
        let mut whole = Whole { dreams: Vec::new(), left_out: Vec::new(), not_found: Vec::new() };
        let mut size = 0;
        let mut once = HashSet::new();
        for id in ids.iter().copied().filter(|id| once.insert(*id)) {
            let Some((_, dream)) = self.dreams.iter().find(|(of, _)| *of == id) else {
                whole.not_found.push(id);
                continue;
            };
            let notes: Vec<_> = self.notes_of(id).map(NoteRead::new).collect();
            let tied = |entry: Uuid| self.ties.contains(&(entry, id));
            let entries: Vec<_> = self.entries().filter(|e| tied(e.id)).collect();
            let length = dream.original.len()
                + notes.iter().map(|n| n.text.len()).sum::<usize>()
                + entries.iter().map(EntryRead::len).sum::<usize>();
            // The first one always comes, however long.
            if size > 0 && size + length > MAX_ANSWER {
                whole.left_out.push(id);
                continue;
            }
            size += length.max(1);
            let connected = self.links.iter().filter_map(|link| {
                let other = match id {
                    _ if link.dream_id == id => link.other_id,
                    _ if link.other_id == id => link.dream_id,
                    _ => return None,
                };
                Some(LinkRead { id: other, why: link.why.as_deref() })
            });
            whole.dreams.push(DreamRead {
                id,
                dream,
                notes,
                feelings: self.feelings_of(id).map(FeelingRead::new).collect(),
                elements: self
                    .elements_of(id)
                    .map(|(element, proposed)| ElementRead { kind: element.kind, name: &element.name, proposed })
                    .collect(),
                connected_dreams: connected.collect(),
                entries,
            });
        }
        whole
    }

    /// How the user felt when awake, and what they wrote apart from dreams and symbols.
    pub fn days(&self, days: &Days) -> Awake<'_> {
        let within = |day: NaiveDate| days.from.is_none_or(|from| day >= from) && days.to.is_none_or(|to| day <= to);
        Awake {
            check_ins: self
                .check_ins
                .iter()
                .filter(|(_, c)| within(c.day))
                .map(|(id, c)| CheckInRead {
                    day: c.day,
                    mood: c.mood,
                    feelings: self
                        .feelings
                        .iter()
                        .filter(|f| f.check_in_id == Some(*id))
                        .map(FeelingRead::new)
                        .collect(),
                })
                .collect(),
            notes: self
                .notes
                .iter()
                .filter(|n| n.dream_id.is_none() && n.element_id.is_none() && n.about_id.is_none() && within(n.day))
                .map(NoteRead::new)
                .collect(),
            entries: self
                .entries()
                .filter(|e| {
                    let mut days = e.entry.days().into_iter().flatten().peekable();
                    days.peek().is_none() || days.any(within)
                })
                .collect(),
        }
    }
}

/// Lower case and without Polish marks, as people often leave them out.
fn fold(text: &str) -> String {
    text.trim()
        .to_lowercase()
        .chars()
        .map(|c| match c {
            'ą' => 'a',
            'ć' => 'c',
            'ę' => 'e',
            'ł' => 'l',
            'ń' => 'n',
            'ó' => 'o',
            'ś' => 's',
            'ź' | 'ż' => 'z',
            c => c,
        })
        .collect()
}

#[derive(Default, Deserialize)]
pub struct Search {
    query: Option<String>,
    element: Option<String>,
    feeling: Option<String>,
    from: Option<NaiveDate>,
    to: Option<NaiveDate>,
    limit: Option<usize>,
    offset: Option<usize>,
}

#[derive(Deserialize)]
pub struct Days {
    from: Option<NaiveDate>,
    to: Option<NaiveDate>,
}

#[derive(Serialize)]
pub struct Overview<'a> {
    dreams: usize,
    nights_not_remembered: usize,
    first_day: Option<NaiveDate>,
    last_day: Option<NaiveDate>,
    elements: Vec<ElementSeen<'a>>,
    feelings: Vec<FeelingSeen<'a>>,
    insights: usize,
    rituals: usize,
    synchronicities: usize,
}

#[derive(Serialize)]
struct ElementSeen<'a> {
    kind: ElementKind,
    name: &'a str,
    dreams: usize,
    /// What it means to the user, in their words.
    meaning: Vec<&'a str>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    associations: Vec<&'a str>,
    /// One sentence of the user's that says it all, the latest.
    #[serde(skip_serializing_if = "Option::is_none")]
    motto: Option<&'a str>,
    /// A chat's, which the user let in. Not their words.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    hypotheses: Vec<&'a str>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    related: Vec<RelatedSeen<'a>>,
}

#[derive(Serialize)]
struct RelatedSeen<'a> {
    kind: ElementKind,
    name: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    why: Option<&'a str>,
}

#[derive(Serialize)]
struct FeelingSeen<'a> {
    name: &'a str,
    dreams: usize,
}

#[derive(Serialize)]
pub struct Found<'a> {
    total: usize,
    dreams: Vec<Short<'a>>,
    more: bool,
}

#[derive(Serialize)]
struct Short<'a> {
    id: Uuid,
    kind: EntryKind,
    day: NaiveDate,
    day_certain: bool,
    title: Option<&'a str>,
    beginning: String,
    elements: Vec<&'a str>,
    feelings: Vec<&'a str>,
}

#[derive(Serialize)]
pub struct Whole<'a> {
    dreams: Vec<DreamRead<'a>>,
    /// Too long to come with the others.
    left_out: Vec<Uuid>,
    not_found: Vec<Uuid>,
}

#[derive(Serialize)]
struct DreamRead<'a> {
    id: Uuid,
    #[serde(flatten)]
    dream: &'a Dream,
    notes: Vec<NoteRead<'a>>,
    feelings: Vec<FeelingRead<'a>>,
    elements: Vec<ElementRead<'a>>,
    connected_dreams: Vec<LinkRead<'a>>,
    entries: Vec<EntryRead<'a>>,
}

/// What the user keeps apart from dreams.
#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Entry {
    Insight(Insight),
    Ritual(Ritual),
    Synchronicity(Synchronicity),
}

impl Entry {
    fn days(&self) -> [Option<NaiveDate>; 2] {
        match self {
            Self::Insight(i) => [i.day, None],
            Self::Ritual(r) => [r.prepared, r.performed],
            Self::Synchronicity(s) => [s.foreseen, s.happened],
        }
    }
}

#[derive(Serialize)]
struct EntryRead<'a> {
    id: Uuid,
    #[serde(flatten)]
    entry: &'a Entry,
    notes: Vec<NoteRead<'a>>,
    feelings: Vec<FeelingRead<'a>>,
    connected: Vec<Connected<'a>>,
    /// What is in them comes one by one (`routes/photos.rs`).
    photos: Vec<Uuid>,
}

impl EntryRead<'_> {
    fn len(&self) -> usize {
        serde_json::to_string(self).map_or(0, |text| text.len())
    }
}

#[derive(Serialize)]
struct Connected<'a> {
    id: Uuid,
    #[serde(rename = "type")]
    kind: &'static str,
    name: Option<&'a str>,
}

/// A connection with another dream.
#[derive(Serialize)]
struct LinkRead<'a> {
    id: Uuid,
    why: Option<&'a str>,
}

#[derive(Serialize)]
struct NoteRead<'a> {
    kind: NoteKind,
    origin: Option<Origin>,
    day: NaiveDate,
    text: &'a str,
    proposed: bool,
}

impl<'a> NoteRead<'a> {
    fn new(n: &'a Note) -> Self {
        Self { kind: n.kind, origin: n.origin, day: n.day, text: &n.text, proposed: n.proposed }
    }
}

#[derive(Serialize)]
struct FeelingRead<'a> {
    phase: Phase,
    name: &'a str,
    intensity: Option<Intensity>,
    proposed: bool,
}

impl<'a> FeelingRead<'a> {
    fn new(f: &'a Feeling) -> Self {
        Self { phase: f.phase, name: &f.name, intensity: f.intensity, proposed: f.proposed }
    }
}

#[derive(Serialize)]
struct ElementRead<'a> {
    kind: ElementKind,
    name: &'a str,
    proposed: bool,
}

#[derive(Serialize)]
pub struct Awake<'a> {
    check_ins: Vec<CheckInRead<'a>>,
    notes: Vec<NoteRead<'a>>,
    entries: Vec<EntryRead<'a>>,
}

#[derive(Serialize)]
struct CheckInRead<'a> {
    day: NaiveDate,
    mood: Option<Mood>,
    feelings: Vec<FeelingRead<'a>>,
}
