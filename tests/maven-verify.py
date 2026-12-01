"""Run Maven verification against an isolated Compose project."""
import argparse
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
SQL_MODULES = {"auth-service", "friend-service", "media-service"}
MODULES = SQL_MODULES | {"api-gateway", "chat-service", "notification-service"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, default=ROOT)
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--project", required=True)
    parser.add_argument("modules", nargs="+", choices=sorted(MODULES))
    args = parser.parse_args()
    maven = shutil.which("mvn")
    if not maven:
        parser.error("Maven (mvn) is required on PATH")

    compose = [
        "docker", "compose", "-p", args.project, "--env-file", str(args.env_file.resolve()),
        "-f", str(ROOT / "docker-compose.yml"), "-f", str(ROOT / "tests/compose.verify.yml"),
    ]
    services = json.loads(subprocess.check_output(compose + ["config", "--format", "json"]))["services"]
    env = dict(os.environ)
    env.update(
        JAVA_TOOL_OPTIONS=(env.get("JAVA_TOOL_OPTIONS", "") + " -Duser.timezone=UTC").strip(),
        JWT_SECRET=services["auth-service"]["environment"]["JWT_SECRET"],
        APP_FIREBASE_ENABLED="false",
    )
    postgres = compose + ["exec", "-T", "postgres-db"]

    def address(service, port):
        return subprocess.check_output(compose + ["port", service, str(port)], text=True).strip()

    for module in args.modules:
        module_env = env.copy()
        if module == "chat-service":
            module_env["SPRING_DATA_MONGODB_URI"] = (
                f"mongodb://{address('chat-mongo', 27017)}/verify_{secrets.token_hex(6)}"
            )
        if module == "media-service":
            minio = services["minio"]["environment"]
            module_env.update(
                MINIO_URL=f"http://{address('minio', 9000)}",
                MINIO_ACCESS_KEY=minio["MINIO_ROOT_USER"],
                MINIO_SECRET_KEY=minio["MINIO_ROOT_PASSWORD"],
                MINIO_BUCKET="verify-objects",
            )
        database = None
        if module in SQL_MODULES:
            database = "verify_" + secrets.token_hex(6)
            module_env.update(
                SPRING_DATASOURCE_URL=f"jdbc:postgresql://{address('postgres-db', 5432)}/{database}",
                SPRING_DATASOURCE_USERNAME="postgres",
                SPRING_DATASOURCE_PASSWORD=services["postgres-db"]["environment"]["POSTGRES_PASSWORD"],
                SPRING_FLYWAY_BASELINE_ON_MIGRATE="false",
            )
            subprocess.run(postgres + ["createdb", "-U", "postgres", database], check=True)
        print(f"Verifying {module}", flush=True)
        try:
            result = subprocess.run(
                [maven, "-B", "-ntp", "clean", "verify"], env=module_env, cwd=args.checkout / module,
            )
        finally:
            if database:
                cleanup = subprocess.run(postgres + ["dropdb", "-U", "postgres", "--if-exists", database])
        if result.returncode:
            return result.returncode
        if database and cleanup.returncode:
            return cleanup.returncode
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
