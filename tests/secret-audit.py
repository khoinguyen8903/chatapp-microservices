"""Scan tracked runtime text and unique Git history blobs. Never print matched values."""
import argparse
import collections
import re
import subprocess
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--history", action="store_true")
args = parser.parse_args()
assignment = re.compile(r"""(?im)^\s*(?:-\s*)?(?:["']?)(SPRING_MAIL_PASSWORD|MAIL_PASSWORD|SMTP_PASSWORD|POSTGRES_PASSWORD|SPRING_DATASOURCE_PASSWORD|MINIO_ROOT_PASSWORD|MINIO_SECRET_KEY|MINIO_ACCESS_KEY|JWT_SECRET|TUNNEL_TOKEN|password|secret|access-key|secret-key)["']?[ \t]*[:=][ \t]*([^\r\n#]+)""")
keys = {
    "private key": re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    "cloud access key": re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    "provider token": re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,})\b"),
    "Google web key (public client configuration)": re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b"),
}

def matches(data):
    if b"\0" in data[:4096]:
        return set()
    text = data.decode("utf-8", errors="replace")
    findings = {key for key, pattern in keys.items() if pattern.search(text)}
    for name, value in assignment.findall(text):
        value = value.strip().strip("'\", ")
        if not value or value.lower() in {"false", "true", "null"}:
            continue
        if value.startswith("${"):
            fallback = re.fullmatch(r"\$\{\w+:([^?}][^}]*)}", value)
            if fallback and fallback.group(1) != "-" and not fallback.group(1).startswith("$"):
                findings.add(name + " literal fallback")
        elif name.upper() in {"SPRING_MAIL_PASSWORD", "MAIL_PASSWORD", "SMTP_PASSWORD"} and re.fullmatch(r"[\w.-]+(?: [\w.-]+)*", value):
            findings.add(name)
        elif value.startswith(("{", "$", "this.", "process.", "secrets.", "new ", "val.", "config.")) or " " in value or "(" in value or value.endswith(";"):
            continue
        elif re.fullmatch(r"[A-Za-z0-9+/=_@.!:-]+", value):
            findings.add(name)
    return findings

def fixture(path):
    return path.startswith(("tests/", "docs/", ".github/")) or "/src/test/" in path or path.endswith((".md", ".spec.ts")) or "/test" in path

def git(*cmd):
    return subprocess.check_output(["git", *cmd])

if args.history:
    objects = {}
    for row in git("rev-list", "--objects", "--all").decode(errors="replace").splitlines():
        oid, sep, name = row.partition(" ")
        if sep and name.endswith((".yml", ".yaml", ".properties", ".env", ".ts", ".js", ".json", ".java", ".xml", ".sh", ".ps1", ".cjs", ".md", ".py", ".conf")):
            objects[oid] = name
    counts = collections.Counter()
    process = subprocess.Popen(["git", "cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    for oid, name in objects.items():
        process.stdin.write((oid + "\n").encode())
        process.stdin.flush()
        _, kind, size = process.stdout.readline().split()
        blob = process.stdout.read(int(size))
        process.stdout.read(1)
        if kind == b"blob":
            for key in matches(blob):
                counts[(name, key)] += 1
    process.stdin.close()
    process.wait()
    for (name, key), count in sorted(counts.items()):
        print(f"{name} | {key} | {count} distinct historical blobs | [redacted]")
else:
    bad = 0
    for name in git("ls-files", "-co", "--exclude-standard", "-z").decode().split("\0"):
        path = Path(name)
        if not name or not path.is_file() or path.suffix.lower() in (".xlsx", ".png", ".mp3", ".ico") or path.stat().st_size > 3000000:
            continue
        for key in sorted(matches(path.read_bytes())):
            is_fixture = fixture(name)
            print(f"{'fixture/doc' if is_fixture else 'runtime'} | {name} | {key} | [redacted]")
            bad += int(not is_fixture)
    print(f"Tracked/runtime candidates: {bad}")
    raise SystemExit(bool(bad))
