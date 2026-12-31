-- Whole dreams that a user's agent proposes. They wait here, apart from `records`, until the user decides in the app; a phone
-- never gets them with the journal. Afterwards only a trace without any content stays, so the same entry is not proposed again.
CREATE TABLE dream_proposals (
    user_id      uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    id           uuid NOT NULL,
    -- Where the entry comes from, and its id there, both given by the agent.
    source       text NOT NULL,
    external_id  text NOT NULL,
    status       text NOT NULL DEFAULT 'waiting' CHECK (status IN ('waiting', 'accepted', 'rejected')),
    -- What is proposed; null once decided.
    entry        jsonb CHECK ((entry IS NOT NULL) = (status = 'waiting')),
    -- The dream in the journal that an accepted one became.
    dream_id     uuid,
    proposed_at  timestamptz NOT NULL DEFAULT now(),
    decided_at   timestamptz,
    PRIMARY KEY (user_id, id),
    UNIQUE (user_id, source, external_id)
);
