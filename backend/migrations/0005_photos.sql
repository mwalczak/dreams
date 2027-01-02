-- What is in the photos of the journal. Each belongs to a record of the kind `photo`, and goes when that is deleted.
CREATE TABLE photos (
    user_id     uuid NOT NULL,
    id          uuid NOT NULL,
    data        bytea NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, id),
    FOREIGN KEY (user_id, id) REFERENCES records (user_id, id) ON DELETE CASCADE
);
-- Pictures don't get smaller by compressing them again.
ALTER TABLE photos ALTER COLUMN data SET STORAGE EXTERNAL;
