CREATE TABLE users (
    id             uuid PRIMARY KEY,
    email          text NOT NULL,
    name           text,
    -- Google's stable account id; null until the first sign-in.
    google_sub     text UNIQUE,
    -- The number of this user's last change; see `records`.
    last_revision  bigint NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX users_email_key ON users (lower(email));

-- Only the SHA-256 of a session token is stored.
CREATE TABLE sessions (
    id          uuid PRIMARY KEY,
    user_id     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    hash        bytea NOT NULL UNIQUE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL
);
CREATE INDEX sessions_user_id ON sessions (user_id);

-- At most one key a user, for their own AI agent: its hash, and a copy sealed with KEY_SECRET to show again.
CREATE TABLE agent_keys (
    user_id       uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    id            uuid NOT NULL,
    hash          bytea NOT NULL UNIQUE,
    sealed        bytea NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    last_used_at  timestamptz
);

-- The records of the phone's journal, as it sends them. `revision` is the user's own counter: each change gets the next
-- number, so a phone asks only for what came after the last number it has seen. The body of a deleted record is emptied.
CREATE TABLE records (
    user_id     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    id          uuid NOT NULL,
    kind        text NOT NULL,
    revision    bigint NOT NULL,
    created_at  timestamptz NOT NULL,
    changed_at  timestamptz NOT NULL,
    deleted_at  timestamptz,
    body        jsonb NOT NULL,
    -- With the user in it, a record can never be reached or overwritten through another account.
    PRIMARY KEY (user_id, id),
    UNIQUE (user_id, revision)
);
