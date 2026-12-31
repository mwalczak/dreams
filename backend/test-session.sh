#!/bin/sh
# For trying the phone's code against a running API, on an empty test database only: makes a user, and prints the token of a
# session and that of a connected chat.
set -eu
random() { head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
token="dreams_$(random)"
chat="dreams_chat_$(random)"
psql -q "$DATABASE_URL" -v ON_ERROR_STOP=1 -v token="$token" -v chat="$chat" -v email="$1" <<'SQL'
WITH someone AS (INSERT INTO users (id, email) VALUES (gen_random_uuid(), :'email') RETURNING id),
session AS (
  INSERT INTO sessions (id, user_id, hash, expires_at)
  SELECT gen_random_uuid(), id, sha256(convert_to(:'token', 'UTF8')), now() + interval '1 hour' FROM someone
)
INSERT INTO oauth_grants (id, user_id, client_id, client_name) SELECT gen_random_uuid(), id, 'test', 'Test' FROM someone;
INSERT INTO oauth_tokens (hash, grant_id, kind, expires_at)
SELECT sha256(convert_to(:'chat', 'UTF8')), g.id, 'access', now() + interval '1 hour'
FROM oauth_grants g JOIN users u ON u.id = g.user_id WHERE u.email = :'email';
SQL
echo "$token $chat"
