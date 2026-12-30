#!/bin/sh
# For trying the phone's code against a running API, on an empty test database only: makes a user and prints a session token.
set -eu
token="dreams_$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
psql -q "$DATABASE_URL" -v ON_ERROR_STOP=1 -v token="$token" -v email="$1" <<'SQL'
WITH someone AS (INSERT INTO users (id, email) VALUES (gen_random_uuid(), :'email') RETURNING id)
INSERT INTO sessions (id, user_id, hash, expires_at)
SELECT gen_random_uuid(), id, sha256(convert_to(:'token', 'UTF8')), now() + interval '1 hour' FROM someone;
SQL
echo "$token"
