#!/usr/bin/env bash
# Run as root on vm-chatify-demo before replacing the application containers.
set -euo pipefail
umask 077
out=/opt/chatify/rollback/e6ef228-$(date -u +%Y%m%dT%H%M%SZ)
mkdir -m 700 "$out"
cd "$out"
cp -a /opt/chatify/deploy ./deploy
git -c safe.directory=/opt/chatify/source -C /opt/chatify/source rev-parse HEAD > source-revision
git -c safe.directory=/opt/chatify/source -C /opt/chatify/source diff --binary > source.patch
docker ps --filter label=com.docker.compose.project=chatify --format '{{.Names}} {{.Image}} {{.ID}}' > containers.txt
docker inspect --format '{{.Name}} {{.Image}} {{range .Mounts}}{{.Name}}:{{.Destination}} {{end}}' $(docker ps -q --filter label=com.docker.compose.project=chatify) > image-and-volume-ids.txt
for spec in 'postgres-db authdb' 'media-db mediadb' 'friend-db frienddb'; do
    read -r container db <<< "$spec"
    docker exec "$container" pg_dump -U postgres -Fc "$db" > "$db.dump"
    docker exec -i "$container" pg_restore --list < "$db.dump" > "$db.toc"
done
docker exec chat-mongo mongodump --quiet --db chatdb --archive --gzip > chatdb.gz
gzip -t chatdb.gz
docker exec minio tar czf - -C /data . > objects.tar.gz
tar tzf objects.tar.gz > objects.list
docker exec chat-redis redis-cli --rdb /tmp/chatify-release-backup.rdb >/dev/null
docker cp chat-redis:/tmp/chatify-release-backup.rdb redis.rdb
docker exec chat-redis redis-check-rdb /tmp/chatify-release-backup.rdb >/dev/null
python3 - <<'PY'
import json, urllib.request as u, zipfile
base = "http://127.0.0.1:18025/api/v1/"
start = 0
with zipfile.ZipFile("mailbox.zip", "w", zipfile.ZIP_DEFLATED) as output:
    while True:
        page = json.load(u.urlopen(base + "messages?limit=100&start=" + str(start)))
        for msg in page["messages"]:
            key = msg["ID"]
            output.writestr(key+".eml", u.urlopen(base+"message/"+key+"/raw").read())
        start += len(page["messages"])
        if start >= page["total"] or not page["messages"]:
            break
with zipfile.ZipFile("mailbox.zip") as archive:
    assert archive.testzip() is None
PY
sha256sum *.dump chatdb.gz objects.tar.gz redis.rdb mailbox.zip > SHA256SUMS
sha256sum -c SHA256SUMS
echo "$out"
