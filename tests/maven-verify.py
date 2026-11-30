"""Run Maven modules against the disposable Compose project specified by the caller."""
import argparse
import os
from pathlib import Path
import secrets
import shutil
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("--checkout", type=Path, default=Path.cwd())
parser.add_argument("--env-file", type=Path, required=True)
parser.add_argument("--project", required=True)
parser.add_argument("modules", nargs="+")
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
values = dict(line.split("=", 1) for line in args.env_file.read_text().splitlines() if line and not line.startswith("#"))
compose = ["docker", "compose", "-p", args.project, "--env-file", str(args.env_file.resolve()),
           "-f", str(root / "docker-compose.yml"), "-f", str(root / "tests/compose.verify.yml")]
env = dict(os.environ, **{k: v for k,v in values.items() if k not in os.environ})
env.update(JAVA_TOOL_OPTIONS="-Duser.timezone=UTC", SPRING_DATA_MONGODB_URI="mongodb://127.0.0.1:47017/verify",
           MINIO_URL="http://127.0.0.1:49001", MINIO_BUCKET="verify-objects", APP_FIREBASE_ENABLED="false",
           SPRING_DATASOURCE_USERNAME="postgres", SPRING_DATASOURCE_PASSWORD=values["AUTH_DB_PASSWORD"])
for module in args.modules:
    if module in ("auth-service", "media-service", "friend-service"):
        database = "verify_" + secrets.token_hex(6)
        subprocess.run(compose + ["exec","-T","postgres-db","createdb","-U","postgres",database], check=True)
        env["SPRING_DATASOURCE_URL"] = "jdbc:postgresql://127.0.0.1:45432/" + database
    subprocess.run([shutil.which("mvn"), "-B", "-ntp", "clean", "verify"], env=env,
                   cwd=args.checkout/module, check=True)
