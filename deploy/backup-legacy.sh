#!/usr/bin/env bash
# Run as root on vm-chatify-demo before replacing the application containers.
# LEGACY_ROOT, LEGACY_PROJECT and MAILPIT_URL can select a disposable stack.
set -euo pipefail
umask 077
root=$(realpath "${LEGACY_ROOT:-/opt/chatify}")
project=${LEGACY_PROJECT:-chatify}
export MAILPIT_URL=${MAILPIT_URL:-http://127.0.0.1:18025}
source_git=(git -c safe.directory="$root/source" -C "$root/source")
revision=$("${source_git[@]}" rev-parse HEAD)
running=(docker ps --filter "label=com.docker.compose.project=$project")
ids=$("${running[@]}" -q)
[[ -n "$ids" ]] || { echo "No running containers in Compose project $project" >&2; exit 1; }
mapfile -t containers <<< "$ids"
container_id() {
    local id
    id=$("${running[@]}" -q --filter "label=com.docker.compose.service=$1")
    if [[ -z "$id" || "$id" == *$'\n'* ]]; then
        echo "Expected one running $1 container in $project" >&2
        return 1
    fi
    printf '%s\n' "$id"
}
mongo=$(container_id chat-mongo)
storage=$(container_id minio)
redis=$(container_id redis)
mkdir -p "$root/rollback"
out="$root/rollback/${revision:0:12}-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -m 700 "$out"
cd "$out"
cp -a "$root/deploy" ./deploy
printf '%s\n' "$revision" > source-revision
"${source_git[@]}" diff --binary HEAD > source.patch
"${running[@]}" --format '{{.Names}} {{.Image}} {{.ID}}' > containers.txt
docker inspect --format '{{.Name}} {{.Image}} {{range .Mounts}}{{.Name}}:{{.Destination}} {{end}}' "${containers[@]}" > image-and-volume-ids.txt
for spec in 'postgres-db authdb' 'media-db mediadb' 'friend-db frienddb'; do
    read -r service db <<< "$spec"
    container=$(container_id "$service")
    docker exec "$container" pg_dump -U postgres -Fc "$db" > "$db.dump"
    docker exec -i "$container" pg_restore --list < "$db.dump" > "$db.toc"
done
docker exec "$mongo" mongodump --quiet --db chatdb --archive --gzip > chatdb.gz
gzip -t chatdb.gz
docker exec "$storage" tar czf - -C /data . > objects.tar.gz
tar tzf objects.tar.gz > objects.list
redis_tmp=$(docker exec "$redis" mktemp /tmp/chatify-release-backup.XXXXXX)
trap 'docker exec "$redis" rm -f "$redis_tmp" >/dev/null' EXIT
docker exec "$redis" redis-cli --rdb "$redis_tmp" >/dev/null
docker exec "$redis" redis-check-rdb "$redis_tmp" >/dev/null
docker cp "$redis:$redis_tmp" redis.rdb
docker exec "$redis" rm -f "$redis_tmp"
trap - EXIT
python3 - <<'PY'
import json, os, urllib.request as u, zipfile
base = os.environ["MAILPIT_URL"].rstrip("/") + "/api/v1/"
start = 0
with zipfile.ZipFile("mailbox.zip", "w", zipfile.ZIP_DEFLATED) as output:
    while True:
        with u.urlopen(base + "messages?limit=100&start=" + str(start), timeout=15) as response:
            page = json.load(response)
        for msg in page["messages"]:
            key = msg["ID"]
            with u.urlopen(base + "message/" + key + "/raw", timeout=15) as response:
                output.writestr(key + ".eml", response.read())
        start += len(page["messages"])
        if start >= page["total"] or not page["messages"]:
            break
with zipfile.ZipFile("mailbox.zip") as archive:
    if archive.testzip() is not None:
        raise RuntimeError("Mailpit export failed its ZIP integrity check")
PY
sha256sum authdb.dump mediadb.dump frienddb.dump chatdb.gz objects.tar.gz redis.rdb mailbox.zip > SHA256SUMS.pending
sha256sum -c SHA256SUMS.pending
mv SHA256SUMS.pending SHA256SUMS
echo "$out"
