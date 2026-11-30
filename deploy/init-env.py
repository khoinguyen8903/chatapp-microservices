"""Create a new local/staging environment. Existing files are preserved."""
import argparse
import os
import secrets
from pathlib import Path
from urllib.parse import urlsplit

parser = argparse.ArgumentParser()
parser.add_argument("file", type=Path)
parser.add_argument("--url", default="http://localhost:3000")
parser.add_argument("--port", type=int, default=3000)
args = parser.parse_args()
url = urlsplit(args.url)
if url.scheme not in ("http", "https") or not url.hostname or url.username or url.path not in ("", "/") or url.query or url.fragment:
    parser.error("--url must be an HTTP(S) origin")
keys = ["JWT_SECRET", "AUTH_DB_PASSWORD", "MEDIA_DB_PASSWORD", "FRIEND_DB_PASSWORD", "MINIO_SECRET_KEY"]
values = {key: secrets.token_hex(32) for key in keys}
values.update(MINIO_ACCESS_KEY=secrets.token_hex(10), CHATIFY_PUBLIC_URL=args.url.rstrip("/"), FRONTEND_PORT=str(args.port))
with os.fdopen(os.open(args.file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as output:
    output.writelines(f"{key}={value}\n" for key, value in values.items())
