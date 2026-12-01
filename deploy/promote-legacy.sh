#!/usr/bin/env bash
# Run as root on vm-chatify-demo. Keep baseline services and all data volumes available.
set -euo pipefail
: "${RELEASE_TAG:?}" "${BACKUP_DIR:?}"
[[ "$RELEASE_TAG" =~ ^[a-f0-9]{40}$ ]]
export RELEASE_TAG
BACKUP_DIR=$(realpath "$BACKUP_DIR")
root=/opt/chatify
legacy=$root/deploy
cd "$root/releases/$RELEASE_TAG"
exec 9>"$legacy/.promote-legacy.lock"
flock -n 9
if [[ -s "$legacy/active-revision" ]] || grep -Fq 'reverse_proxy candidate-frontend:80' "$legacy/Caddyfile"; then
    echo 'Legacy promotion requires the baseline frontend to be active' >&2
    exit 1
fi
(cd "$BACKUP_DIR" && sha256sum -c SHA256SUMS)
grep -Fxq "    reverse_proxy frontend:80" deploy/Caddyfile
apps=(auth-service media-service friend-service chat-service notification-service api-gateway frontend)
for app in "${apps[@]}"; do
    [[ "$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "chatify-release/$app:$RELEASE_TAG")" == "$RELEASE_TAG" ]]
done
bash deploy/check-legacy-schema.sh -p chatify --project-directory "$root/source" \
    --env-file "$legacy/.env" -f "$root/source/docker-compose.yml" -f "$legacy/compose.azure.yml" -f "$legacy/compose.https.yml"
for net in apps edge data; do
    if ! docker network inspect "chatify_live_$net" >/dev/null 2>&1; then
        flags=()
        [[ "$net" != data ]] || flags+=(--internal)
        docker network create "${flags[@]}" "chatify_live_$net" >/dev/null
    fi
done
attach() {
    local networks
    networks=$(docker inspect --format '{{range $name, $_ := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$2")
    if ! grep -Fxq "$1" <<< "$networks"; then
        docker network connect --alias "$3" "$1" "$2"
    fi
}
for spec in 'postgres-db postgres-db' 'friend-db friend-db' 'media-db media-db' 'minio minio' \
            'chat-redis redis' 'chat-mongo chat-mongo' 'chatify-mailpit-1 mailpit'; do
    read -r container alias <<< "$spec"
    attach chatify_live_data "$container" "$alias"
done
export FRONTEND_PORT=43100 ADOPT_VERIFIED_SCHEMA=true
dc=(docker compose -p chatify-live --env-file "$legacy/.env" -f docker-compose.yml -f deploy/compose.legacy-data.yml)
# Existing datastore containers belong to the original Compose project.
"${dc[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 300 "${apps[@]}"
ready=false
for ((attempt = 0; attempt < 100; attempt++)); do
    if curl -fsS --max-time 5 http://127.0.0.1:43100/actuator/health 2>/dev/null | grep -q '"UP"'; then ready=true; break; fi
    sleep 2
done
[[ "$ready" == true ]] || { echo 'Candidate health check timed out' >&2; exit 1; }
# Attach the candidate under a distinct alias so Caddy's existing upstream
# continues to resolve to the baseline until the configuration reload.
frontend=$("${dc[@]}" ps -q frontend)
[[ -n "$frontend" ]]
attach chatify_live_edge "$frontend" candidate-frontend
attach chatify_live_edge chatify-https-1 ingress
docker exec chatify-https-1 wget -q -O /dev/null http://candidate-frontend/actuator/health
config=$(mktemp -d "$legacy/.promotion.XXXXXX")
restore=false
finish() {
    local status=$?
    if [[ "$restore" == true && -e "$config/active-revision" ]]; then
        if ! cat "$config/original" > "$legacy/Caddyfile" ||
            ! docker exec chatify-https-1 caddy reload --config /etc/caddy/Caddyfile; then
            echo "Could not restore Caddy. The previous configuration is in $config/original" >&2
            return 1
        fi
    fi
    rm -f "$config/original" "$config/candidate" "$config/active-revision"
    rmdir "$config"
    return "$status"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
cp "$legacy/Caddyfile" "$config/original"
sed 's/reverse_proxy frontend:80/reverse_proxy candidate-frontend:80/' deploy/Caddyfile > "$config/candidate"
docker exec -i chatify-https-1 caddy validate --config /dev/stdin --adapter caddyfile < "$config/candidate"
printf '%s\n' "$RELEASE_TAG" > "$config/active-revision"
restore=true
cat "$config/candidate" > "$legacy/Caddyfile"
docker exec chatify-https-1 caddy reload --config /etc/caddy/Caddyfile
health=$(curl --retry 4 --max-time 10 --fail -sS https://chatify-demo.eastasia.cloudapp.azure.com/actuator/health)
grep -q '"UP"' <<< "$health"
mv "$config/active-revision" "$legacy/active-revision"
echo "Serving $RELEASE_TAG"
