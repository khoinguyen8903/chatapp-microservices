#!/usr/bin/env bash
# Run on the demo VM in the release checkout with staging running.
# LEGACY_ROOT, LEGACY_PROJECT and STAGE_PROJECT can select disposable stacks.
set -euo pipefail
: "${RELEASE_TAG:?}" "${STAGE_ENV:?}"
export RELEASE_TAG
STAGE_ENV=$(realpath "$STAGE_ENV")
root=$(realpath "${LEGACY_ROOT:-/opt/chatify}")
legacy_project=${LEGACY_PROJECT:-chatify}
stage_project=${STAGE_PROJECT:-chatify-stage}
[[ "$legacy_project" != "$stage_project" ]] || { echo 'Use a separate staging project' >&2; exit 1; }
cd "$(dirname "$(realpath "$0")")/.."
legacy=$root/deploy
legacy_options=(-p "$legacy_project" --project-directory "$root/source" --env-file "$legacy/.env"
    -f "$root/source/docker-compose.yml" -f "$legacy/compose.azure.yml" -f "$legacy/compose.https.yml")
bash deploy/check-legacy-schema.sh "${legacy_options[@]}"
dc=(docker compose -p "$stage_project" --env-file "$STAGE_ENV")
database_created=false
container_created=false
cleanup() {
    local status=0
    if [[ "$container_created" == true ]]; then
        docker rm -f "$cname" >/dev/null || status=1
        container_created=false
    fi
    if [[ "$database_created" == true ]]; then
        "${dc[@]}" exec -T "$container" dropdb -U postgres --if-exists "$copy" || status=1
        database_created=false
    fi
    return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
digest() {
    "${dc[@]}" exec -T "$container" pg_dump -U postgres --data-only --exclude-table=flyway_schema_history "$copy" |
        sed '/^\\restrict /d; /^\\unrestrict /d' | sha256sum | cut -d' ' -f1
}
for spec in 'auth postgres-db authdb' 'friend friend-db frienddb' 'media media-db mediadb'; do
    read -r svc container db <<< "$spec"
    copy="rehearsal_$(date +%s%N)_$$"
    "${dc[@]}" exec -T "$container" createdb -U postgres "$copy"
    database_created=true
    docker compose "${legacy_options[@]}" exec -T "$container" pg_dump -U postgres -Fc "$db" |
        "${dc[@]}" exec -T "$container" pg_restore -U postgres -d "$copy" --exit-on-error
    before=$(digest)
    cname="$stage_project-$svc-$copy"
    container_created=true
    "${dc[@]}" run -d --no-deps --pull never --name "$cname" \
        -e SPRING_FLYWAY_BASELINE_ON_MIGRATE=true \
        -e "SPRING_DATASOURCE_URL=jdbc:postgresql://$container:5432/$copy" "$svc-service" >/dev/null
    state=
    deadline=$((SECONDS + 180))
    while ((SECONDS < deadline)); do
        state=$(docker inspect --format '{{.State.Status}} {{.State.Health.Status}}' "$cname")
        [[ "$state" == 'running healthy' ]] && break
        [[ "$state" == running\ * ]] || break
        sleep 2
    done
    if [[ "$state" != 'running healthy' ]]; then
        echo "$svc did not become healthy during migration ($state)" >&2
        docker inspect --format '{{json .State.Health}}' "$cname" >&2
        exit 1
    fi
    after=$(digest)
    [[ "$after" == "$before" ]] || { echo "$db rehearsal data changed during migration" >&2; exit 1; }
    baseline=$("${dc[@]}" exec -T "$container" psql -U postgres -d "$copy" -Atc \
        "select bool_and(success) and bool_or(version = '1' and type = 'BASELINE') from flyway_schema_history")
    [[ "$baseline" == t ]] || { echo "$db rehearsal did not record a successful V1 baseline" >&2; exit 1; }
    echo "$db $copy migrated, Hibernate validated, data SHA256 $before"
    cleanup
done
