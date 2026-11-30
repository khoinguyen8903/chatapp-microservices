#!/usr/bin/env bash
# Run on the demo VM in the release checkout with staging running.
set -euo pipefail
: "${RELEASE_TAG:?}" "${STAGE_ENV:?}"
legacy=/opt/chatify/deploy
bash deploy/check-legacy-schema.sh -p chatify --project-directory /opt/chatify/source \
  --env-file "$legacy/.env" -f /opt/chatify/source/docker-compose.yml -f "$legacy/compose.azure.yml" -f "$legacy/compose.https.yml"
dc=(docker compose -p chatify-stage --env-file "$STAGE_ENV")
for spec in 'auth postgres-db authdb' 'friend friend-db frienddb' 'media media-db mediadb'; do
    read -r svc container db <<< "$spec"
    copy="rehearsal_$(date +%s)"
    "${dc[@]}" exec -T "$container" createdb -U postgres "$copy"
    docker exec "$container" pg_dump -U postgres -Fc "$db" |
        "${dc[@]}" exec -T "$container" pg_restore -U postgres -d "$copy" --exit-on-error
    digest() {
        "${dc[@]}" exec -T "$container" pg_dump -U postgres --data-only --inserts --exclude-table=flyway_schema_history "$copy" |
            sed -n '/^INSERT/p' | LC_ALL=C sort | sha256sum
    }
    before=$(digest)
    cname=$("${dc[@]}" run -d --no-deps -e SPRING_FLYWAY_BASELINE_ON_MIGRATE=true \
        -e "SPRING_DATASOURCE_URL=jdbc:postgresql://$container:5432/$copy" "$svc-service")
    trap 'docker stop "$cname" >/dev/null' EXIT
    for i in $(seq 1 60); do
        state=$(docker inspect --format '{{.State.Health.Status}}' "$cname")
        [[ "$state" == healthy ]] && break
        sleep 2
    done
    [[ "$state" == healthy && "$(digest)" == "$before" ]]
    "${dc[@]}" exec -T "$container" psql -U postgres -d "$copy" -Atc 'select version,type,success from flyway_schema_history order by installed_rank'
    echo "$db $copy migrated, Hibernate validated, data SHA256 $before"
    docker stop "$cname" >/dev/null
    trap - EXIT
done
