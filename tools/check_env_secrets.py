"""Check that every secret in a .env file is set to a real value. Never prints a value.

A secret fails when it is missing, blank, still a placeholder (change-me, changeme, secret,
password, ...), shorter than 16 characters, contains '$' (compose would interpolate it), or has
the same value as another secret (every role and key gets its own).

Usage (from anywhere; stdlib only):
    python -I tools/check_env_secrets.py [--env .env]
Exit status 0 = all secrets fine, 1 = something to fix (one line per secret says what).
Generate a value with: python -c "import secrets; print(secrets.token_urlsafe(32))"
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

SECRETS = [
    "POSTGRES_PASSWORD",
    "TRACKER_APP_PASSWORD",
    "TRACKER_RO_PASSWORD",
    "METABASE_DB_PASSWORD",
    "TRACKER_BACKUP_PASSWORD",
    "MB_ADMIN_PASSWORD",
    "MB_ENCRYPTION_SECRET_KEY",
    "TRACKER_API_TOKEN",
    "TRACKER_MCP_TOKEN",
    "TRACKER_HASH_SALT",
    "WEB_PASSWORD",
]

MIN_LENGTH = 16
PLACEHOLDERS = {"change-me", "changeme", "change_me", "secret", "password", "xxx", "todo", "test"}
LINE = re.compile(r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$")


def parse_env(path):
    """KEY -> value of a compose-style .env file (quotes removed, unquoted comments dropped)."""
    values = {}
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        if not raw.strip() or raw.lstrip().startswith("#"):
            continue
        m = LINE.match(raw)
        if not m:
            continue
        key, value = m.group(1), m.group(2).strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
            value = value[1:-1]
        else:
            value = re.split(r"\s+#", value, maxsplit=1)[0].strip()
        values[key] = value
    return values


def problem(value):
    """What is wrong with one value, or None."""
    if value is None:
        return "missing"
    if not value.strip():
        return "blank"
    if value.strip().lower() in PLACEHOLDERS:
        return "still a placeholder"
    if len(value.strip()) < MIN_LENGTH:
        return f"shorter than {MIN_LENGTH} characters"
    if "$" in value:
        return "contains '$' (compose would interpolate it; generate another value)"
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--env", default=str(ROOT / ".env"), help="the .env file (default: .env)")
    args = parser.parse_args()

    path = Path(args.env)
    if not path.is_file():
        print(f"{args.env}: not found")
        return 1
    values = parse_env(path)
    problems = 0
    seen = {}
    for key in SECRETS:
        value = values.get(key)
        p = problem(value)
        if p is None:
            other = seen.get(value)
            if other:
                p = f"same value as {other}"
            else:
                seen[value] = key
        if p is None:
            print(f"  {key}: ok")
        else:
            print(f"  {key}: {p}")
            problems += 1
    print("OK" if problems == 0 else f"FAILED: {problems} secret(s) to fix in {args.env}")
    return 0 if problems == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
