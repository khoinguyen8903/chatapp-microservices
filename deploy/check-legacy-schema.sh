#!/usr/bin/env bash
# Usage: deploy/check-legacy-schema.sh <compose options...>
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
dc=(docker compose "$@")
normalize() {
  # pg_dump can deparse these text-array casts on the array or on each element.
  sed -E "
    /^$/d
    /CONSTRAINT (friend_requests_status_check|friendships_status_check) CHECK / {
      s/ANY \(ARRAY\[(.*)\]\)/ANY ((ARRAY[\1])::text[])/
      s/\(('[A-Z_]+'::character varying)\)::text/\1/g
    }
  "
}
for item in 'auth postgres-db authdb' 'media media-db mediadb' 'friend friend-db frienddb'; do
  read -r module service database <<< "$item"
  sql="$root/$module-service/src/main/resources/db/migration/V1__initial_schema.sql"
  expected=$(normalize < "$sql" | sha256sum | cut -d' ' -f1)
  actual=$("${dc[@]}" exec -T "$service" pg_dump -U postgres --schema-only --no-owner --no-privileges "$database" |
    sed -n -E '/^CREATE TABLE /,/^\);/p; /^ALTER TABLE ONLY /,+1p; /^CREATE (UNIQUE )?INDEX /p' |
    normalize | sha256sum | cut -d' ' -f1)
  if [[ "$expected" != "$actual" ]]; then echo "$database differs from the verified V1 schema" >&2; exit 1; fi
  echo "$database V1 schema verified $actual"
done
