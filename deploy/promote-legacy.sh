#!/usr/bin/env bash
# Run as root on vm-chatify-demo. Keep baseline services and all data volumes available.
set -euo pipefail
: "${RELEASE_TAG:?}" "${BACKUP_DIR:?}"
[[ "$RELEASE_TAG" =~ ^[a-f0-9]{40}$ ]]
overlay=$(dirname "$(realpath "$0")")/compose.legacy-data.yml
root=/opt/chatify
legacy=$root/deploy
cd "$root/releases/$RELEASE_TAG"
(cd "$BACKUP_DIR" && sha256sum -c SHA256SUMS)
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
    if ! docker network inspect "$1" --format '{{range .Containers}}{{println .Name}}{{end}}' | grep -Fxq "$2"; then
        docker network connect --alias "$3" "$1" "$2"
    fi
}
for spec in 'postgres-db postgres-db' 'friend-db friend-db' 'media-db media-db' 'minio minio' \
            'chat-redis redis' 'chat-mongo chat-mongo' 'chatify-mailpit-1 mailpit'; do
    read -r container alias <<< "$spec"
    attach chatify_live_data "$container" "$alias"
done
export FRONTEND_PORT=43100 ADOPT_VERIFIED_SCHEMA=true
dc=(docker compose -p chatify-live --env-file "$legacy/.env" -f docker-compose.yml -f "$overlay")
# Existing datastore containers belong to the original Compose project.
for app in "${apps[@]}"; do "${dc[@]}" up -d --no-deps --no-build "$app"; done
ready=false
for i in $(seq 1 100); do
    if curl -fsS --max-time 5 http://127.0.0.1:43100/actuator/health 2>/dev/null | grep -q '"UP"'; then ready=true; break; fi
    sleep 2
done
[[ "$ready" == true ]]
# The dedicated edge network contains only Caddy and this frontend. The baseline
# frontend is addressed by its unique container name across proxy reloads.
attach chatify_live_edge chatify-https-1 ingress
docker exec chatify-https-1 wget -q -O /dev/null http://candidate-frontend/actuator/health
rollback() {
    sed 's/reverse_proxy frontend:80/reverse_proxy chat-frontend:80/' "$BACKUP_DIR/deploy/Caddyfile" > "$legacy/Caddyfile"
    docker exec chatify-https-1 caddy reload --config /etc/caddy/Caddyfile
}
trap rollback ERR
sed 's/reverse_proxy frontend:80/reverse_proxy candidate-frontend:80/' deploy/Caddyfile > "$legacy/Caddyfile"
docker exec chatify-https-1 caddy reload --config /etc/caddy/Caddyfile
curl --retry 4 --fail -sS https://chatify-demo.eastasia.cloudapp.azure.com/actuator/health | grep -q '"UP"'
echo "$RELEASE_TAG" > "$legacy/active-revision"
echo "Serving $RELEASE_TAG"
