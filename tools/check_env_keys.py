"""Check that every environment variable the stack reads is documented in .env.example.

Scans docker-compose.yml (${VAR}, ${VAR:-x}, ${VAR:?msg}, $VAR and value-less environment keys)
and src/main/resources/application.yml plus config/sources/*.yml (${VAR:default} with an
upper-case name; lower-case names are property references). Also checks that every variable
application.yml reads is passed to the scraper container, so setting it in .env has an effect.
Since P2-MB also the keys the Metabase provisioning reads (metabase/mbapi.py, get("KEY", ...)):
they must be documented too, except the ones compose always sets for the metabase-provision
container; a key that a host run reads from .env but the container does not receive is noted.

Usage (from anywhere; stdlib only):
    python -I tools/check_env_keys.py [--env .env]
--env additionally checks that a real .env defines every active key of .env.example (names only;
values are never printed). Exit status 0 = all good, 1 = something is missing.
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
COMPOSE = ROOT / "docker-compose.yml"
APP_YML = ROOT / "src" / "main" / "resources" / "application.yml"
SOURCE_YMLS = ROOT / "src" / "main" / "resources" / "config" / "sources"
EXAMPLE = ROOT / ".env.example"
MB_SETTINGS = ROOT / "metabase" / "mbapi.py"

# application.yml variables that are deliberately not passed to the scraper container: compose
# sets DB_URL directly, and these two only shape its default for runs on the host.
HOST_ONLY = {"DB_HOST_PORT", "POSTGRES_DB"}
# Metabase provisioning (metabase/mbapi.py): keys compose sets for the metabase-provision
# container itself (a host run uses their defaults), and keys that only shape a host default.
MB_CONTAINER_SET = {"MB_URL", "TRACKER_DB_HOST", "TRACKER_DB_PORT", "TRACKER_DB_NAME",
                    "TRACKER_RO_USER"}
MB_HOST_ONLY = {"METABASE_HOST_PORT", "APP_HOST_PORT", "POSTGRES_DB"}

ENV_NAME = r"[A-Z][A-Z0-9_]*"
MB_GET = re.compile(r"""\bget\(\s*["'](""" + ENV_NAME + r""")["']""")
BRACED = re.compile(r"(?<!\$)\$\{(" + ENV_NAME + r")(?=[:?\-+}])")
UNBRACED = re.compile(r"(?<!\$)\$(" + ENV_NAME + r")\b")
SPRING = re.compile(r"\$\{(" + ENV_NAME + r")(?=[:}])")
EXAMPLE_KEY = re.compile(r"^\s*(#\s*)?(" + ENV_NAME + r")=")
BARE_ENV_KEY = re.compile(r"^\s+(?:-\s+)?(" + ENV_NAME + r")(?::\s*|\s*)(?:#.*)?$")
ENV_ENTRY_KEY = re.compile(r"^\s+(?:-\s+)?(" + ENV_NAME + r")\s*[:=]")


def read(path):
    return path.read_text(encoding="utf-8")


def strip_comment(line):
    """Drops a YAML comment (good enough for these files: no '#' inside quoted values)."""
    return line.split(" #", 1)[0] if not line.lstrip().startswith("#") else ""


def example_keys():
    active, commented = set(), set()
    for line in read(EXAMPLE).splitlines():
        m = EXAMPLE_KEY.match(line)
        if m:
            (commented if m.group(1) else active).add(m.group(2))
    return active, commented


def compose_vars():
    found = set()
    for line in read(COMPOSE).splitlines():
        line = strip_comment(line)
        found.update(BRACED.findall(line))
        found.update(UNBRACED.findall(line))
    # Value-less keys ("KEY:" or "- KEY") are taken from .env by compose.
    found.update(environment_keys(read(COMPOSE).splitlines(), value_less_only=True))
    return found


def environment_keys(lines, value_less_only=False):
    """Variable names declared in 'environment:' blocks (map or list form)."""
    keys, in_env, env_indent = set(), False, 0
    for line in lines:
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        if re.match(r"^\s+environment:\s*$", line):
            in_env, env_indent = True, indent
            continue
        if in_env:
            if indent <= env_indent:
                in_env = False
                continue
            m = BARE_ENV_KEY.match(line)
            if m is None and not value_less_only:
                m = ENV_ENTRY_KEY.match(line)
            if m:
                keys.add(m.group(1))
    return keys


def spring_vars():
    files = [APP_YML] + sorted(SOURCE_YMLS.glob("*.yml"))
    found = set()
    for path in files:
        for line in read(path).splitlines():
            found.update(SPRING.findall(strip_comment(line)))
    return found


def service_block(name):
    """Lines of one top-level service in docker-compose.yml (indentation-based)."""
    lines = read(COMPOSE).splitlines()
    out, inside = [], False
    for line in lines:
        if re.match(r"^  " + re.escape(name) + r":\s*$", line):
            inside = True
            continue
        if inside:
            if line.strip() and not line.startswith("   ") and not line.lstrip().startswith("#"):
                break
            out.append(line)
    return out


def scraper_env_keys():
    return environment_keys(service_block("scraper"))


def metabase_vars():
    """Keys the Metabase provisioning reads (mbapi.load_settings), minus those compose sets for
    its container."""
    return set(MB_GET.findall(read(MB_SETTINGS))) - MB_CONTAINER_SET


def env_file_keys(path):
    keys = set()
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        m = EXAMPLE_KEY.match(line)
        if m and not m.group(1):
            keys.add(m.group(2))
    return keys


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--env", help="also check a real .env file (names only)")
    args = parser.parse_args()

    active, commented = example_keys()
    documented = active | commented
    in_compose = compose_vars()
    in_spring = spring_vars()
    in_metabase = metabase_vars()
    problems = 0

    print(f".env.example: {len(active)} keys, {len(commented)} optional (commented)")
    print(f"docker-compose.yml: {len(in_compose)} variables; application.yml: {len(in_spring)} variables;"
          f" metabase/mbapi.py: {len(in_metabase)} variables")

    missing = sorted((in_compose | in_spring | in_metabase) - documented)
    print(f"missing in .env.example: {len(missing)}")
    for key in missing:
        sources = (("docker-compose.yml", in_compose), ("application.yml", in_spring),
                   ("metabase/mbapi.py", in_metabase))
        where = [n for n, s in sources if key in s]
        print(f"  {key}  (used in {', '.join(where)})")
    problems += len(missing)

    # A provisioning key compose does not pass to the metabase-provision container works only
    # for a host run (python -I metabase/provision.py reads .env); the container uses its default.
    host_run_only = sorted(in_metabase - environment_keys(service_block("metabase-provision"))
                           - MB_HOST_ONLY)
    if host_run_only:
        print("note: read by metabase/provision.py but not passed to the metabase-provision"
              f" container (only a host run reads them from .env): {' '.join(host_run_only)}")

    passed = scraper_env_keys()
    not_passed = sorted(in_spring - passed - HOST_ONLY)
    print(f"application.yml variables not passed to the scraper container: {len(not_passed)}")
    for key in not_passed:
        print(f"  {key}")
    problems += len(not_passed)

    unused = sorted(documented - in_compose - in_spring - in_metabase)
    if unused:
        print("note: documented but not read by compose, application.yml or metabase/mbapi.py:"
              f" {' '.join(unused)}")

    if args.env:
        missing_env = sorted(active - env_file_keys(args.env))
        print(f"active .env.example keys missing in {args.env}: {len(missing_env)}")
        for key in missing_env:
            print(f"  {key}")
        problems += len(missing_env)

    print("OK" if problems == 0 else f"FAILED: {problems} problem(s)")
    return 0 if problems == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
