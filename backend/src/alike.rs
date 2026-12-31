//! Finds entries that may be the same dream written down twice. It only points at them: whether they are is for the user.
use std::{
    collections::hash_map::DefaultHasher,
    hash::{Hash, Hasher},
};

use chrono::NaiveDate;
use serde::Serialize;

/// Shorter texts share too many words by chance, so only equal ones count.
const FEWEST_WORDS: usize = 6;
/// The part of all different words that both texts have.
const SIMILAR: f64 = 0.6;
const SIMILAR_ON_THE_SAME_DAY: f64 = 0.35;

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Reason {
    SameText,
    SimilarText,
    /// Two entries about the same night without a dream.
    SameDay,
}

/// What is compared of an entry.
pub struct Traits {
    day: NaiveDate,
    /// Of all words in order, whatever the case and punctuation.
    text: u64,
    /// Different words, sorted.
    words: Vec<u64>,
}

fn hash(value: impl Hash) -> u64 {
    let mut hasher = DefaultHasher::new();
    value.hash(&mut hasher);
    hasher.finish()
}

impl Traits {
    /// Of an entry with this text; it is empty when the dream was not remembered.
    pub fn new(day: NaiveDate, text: &str) -> Self {
        let text = text.to_lowercase();
        let mut words: Vec<u64> =
            text.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(hash).collect();
        let text = hash(&words);
        words.sort_unstable();
        words.dedup();
        Self { day, text, words }
    }

    pub fn like(&self, other: &Self) -> Option<Reason> {
        if self.words.is_empty() || other.words.is_empty() {
            return (self.words.is_empty() && other.words.is_empty() && self.day == other.day)
                .then_some(Reason::SameDay);
        }
        if self.text == other.text {
            return Some(Reason::SameText);
        }
        if self.words.len().min(other.words.len()) < FEWEST_WORDS {
            return None;
        }
        let shared = self.words.iter().filter(|w| other.words.binary_search(w).is_ok()).count();
        let all = self.words.len() + other.words.len() - shared;
        let enough = if self.day == other.day { SIMILAR_ON_THE_SAME_DAY } else { SIMILAR };
        (shared as f64 / all as f64 >= enough).then_some(Reason::SimilarText)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_same_dream_written_twice() {
        let on = |day: &str, text: &str| Traits::new(day.parse().unwrap(), text);
        let walk = on("2026-01-02", "Idę przez las. Drzewa szumią, a w oddali widzę światło małego domu.");
        for (other, reason) in [
            (
                on("2025-05-05", "idę przez las drzewa szumią a w oddali widzę światło małego domu"),
                Some(Reason::SameText),
            ),
            (on("2025-05-05", "Idę przez las. Drzewa szumią, w oddali widzę światło domu."), Some(Reason::SimilarText)),
            (on("2026-01-02", "Idę przez las, drzewa cicho szumią i widzę dom."), Some(Reason::SimilarText)),
            (on("2025-05-05", "Idę przez las, drzewa cicho szumią i widzę dom."), None),
            (on("2026-01-02", "Płynę łodzią po jeziorze i słyszę dzwony kościoła."), None),
            (on("2026-01-02", ""), None),
        ] {
            assert_eq!(walk.like(&other), reason);
            assert_eq!(other.like(&walk), reason);
        }
        assert_eq!(on("2026-01-02", "").like(&on("2026-01-02", "")), Some(Reason::SameDay));
        assert_eq!(on("2026-01-02", "").like(&on("2026-01-03", "")), None);
        assert_eq!(on("2026-01-02", "Idę lasem").like(&on("2026-01-02", "Idę lasem nocą")), None);
    }
}
