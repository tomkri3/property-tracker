#!/usr/bin/env python3
"""Public-repo gate: scan every tracked file for secrets, tracking IDs and real-looking personal data.

usage: python -I tools/fixtures/check_public.py [--denylist <file outside the repo>] [--repo <dir>]

* Stdlib only. Run with `python -I`.
* Scans `git ls-files` output, skipping dossiers/ and .claude/ (owned by another workstream)
  and binary files.
* Generic patterns (always on): Google API keys, GTM / GA4 / Clarity IDs, reCAPTCHA site keys,
  map keys passed as `key=`, JWTs, private IPv4 addresses, e-mails outside the example domains,
  Czech phone numbers outside the synthetic allowlist.
* --denylist: one real value per line (the public municipality registry is exempt, see DENYLIST_EXEMPT) ('#' comments allowed). It is used locally only, is never
  committed, and its values are never printed: hits show the file, the line number and the
  denylist entry number.
* Exit 0 when clean, 1 with `file:line` hits otherwise.
"""
import argparse
import os
import re
import subprocess
import sys

EXCLUDED_PREFIXES = ('dossiers/', '.claude/')
# Public municipality registry (ČSÚ / Česká pošta). Its municipality and village names collide with
# denylist entries that are municipality-level by policy, so the denylist does not scan it.
DENYLIST_EXEMPT = {'src/main/resources/geo/zv_cobce_psc.csv'}
EXAMPLE_DOMAINS = {'example.com', 'example.org', 'example.net', 'example.cz', 'example.invalid'}

# Synthetic Czech numbers that may appear in tests and docs (national part, 9 digits, no spaces).
PHONE_ALLOWLIST = {
    '603123456', '777123456', '777654321', '777888999', '596123456', '903123456',
    '123456789', '987654321', '000000000', '456777654', '421903123',
}
# Numbers with a leading 000 are placeholders ("+420 000 000 0NN"), so they are always allowed.
PRICE_AFTER = re.compile(r'\s*(Kč|CZK|m²|m2)')

RULES = [
    ('google-api-key', re.compile(r'AIza[0-9A-Za-z_\-]{35}')),
    ('gtm-id', re.compile(r'GTM-[A-Z0-9]{4,}')),
    ('ga4-id', re.compile(r'(?<![A-Za-z0-9_])G-[A-Z0-9]{8,}(?![A-Za-z0-9])')),
    ('clarity', re.compile(r"clarity\(\s*['\"]set['\"]|clarity\.ms/tag/")),
    ('recaptcha-site-key', re.compile(r'6L[0-9A-Za-z_\-]{38}')),
    ('map-key-param', re.compile(r'key=[0-9A-Za-z_\-]{20,}')),
    ('jwt', re.compile(r'eyJ[0-9A-Za-z_\-]{5,}\.[0-9A-Za-z_\-]{5,}\.[0-9A-Za-z_\-]{5,}')),
    ('private-ipv4', re.compile(
        r'(?<![0-9.])(10\.\d{1,3}\.\d{1,3}\.\d{1,3}|192\.168\.\d{1,3}\.\d{1,3}|'
        r'172\.(1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3})(?![0-9.])')),
    ('email', re.compile(r'(?<![A-Za-z0-9._%+\-])[A-Za-z0-9._%+\-]+@([A-Za-z0-9\-]+\.)+[A-Za-z]{2,}')),
    ('czech-phone', re.compile(
        r'(?<![0-9])(?:\+420|00420)[ \-]?\d{3}[ \-]?\d{3}[ \-]?\d{3}(?![0-9])|'
        r'(?<![0-9.,])[2-9]\d{2}[ \-]\d{3}[ \-]\d{3}(?![0-9])')),
]


def tracked_files(repo):
    out = subprocess.run(['git', '-C', repo, 'ls-files', '-z'], capture_output=True, check=True).stdout
    for name in out.decode('utf-8', 'surrogateescape').split('\0'):
        if name and not name.startswith(EXCLUDED_PREFIXES):
            yield name


def read_text(path):
    with open(path, 'rb') as fh:
        data = fh.read()
    if b'\x00' in data[:8192]:
        return None
    return data.decode('utf-8', 'replace')


def check_email(match):
    domain = match.group(0).rsplit('@', 1)[1].lower()
    return domain not in EXAMPLE_DOMAINS


def check_phone(match, line):
    if PRICE_AFTER.match(line, match.end()):
        return False
    digits = re.sub(r'\D', '', match.group(0))
    if digits.startswith('420'):
        digits = digits[3:]
    if digits.startswith('00420'):
        digits = digits[5:]
    core = digits[-9:]
    return core not in PHONE_ALLOWLIST and not core.startswith('000')


def load_denylist(path):
    values = []
    with open(path, encoding='utf-8') as fh:
        for line in fh:
            v = line.rstrip('\n').rstrip('\r')
            if v and not v.startswith('#'):
                values.append(v)
    return values


def build_denylist_matcher(values):
    """One alternation per kind (numeric values need boundaries); returns (value -> entry number, regexes)."""
    index = {}
    numeric, plain = [], []
    for n, v in enumerate(values, 1):
        if v in index:
            continue
        index[v] = n
        if re.fullmatch(r'[0-9A-Za-z\-\.]+', v) and any(c.isdigit() for c in v):
            numeric.append(v)
        else:
            plain.append(v)
    regexes = []
    for group, bounded in ((numeric, True), (plain, False)):
        if not group:
            continue
        group.sort(key=len, reverse=True)
        body = '|'.join(re.escape(v) for v in group)
        if bounded:
            regexes.append(re.compile(r'(?<![0-9A-Za-z])(?:' + body + r')(?![0-9A-Za-z])'))
        else:
            regexes.append(re.compile('(?:' + body + ')'))
    return index, regexes


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--denylist')
    ap.add_argument('--repo', default=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
    a = ap.parse_args()
    denylist = load_denylist(a.denylist) if a.denylist else []
    deny_index, deny_rx = build_denylist_matcher(denylist)

    hits = []
    scanned = 0
    for name in tracked_files(a.repo):
        text = read_text(os.path.join(a.repo, name))
        if text is None:
            continue
        scanned += 1
        for lineno, line in enumerate(text.split('\n'), 1):
            for rule, rx in RULES:
                for m in rx.finditer(line):
                    if rule == 'email' and not check_email(m):
                        continue
                    if rule == 'czech-phone' and not check_phone(m, line):
                        continue
                    hits.append('%s:%d: [%s]' % (name, lineno, rule))
            for rx in ([] if name in DENYLIST_EXEMPT else deny_rx):
                for m in rx.finditer(line):
                    hits.append('%s:%d: [denylist #%d]' % (name, lineno, deny_index[m.group(0)]))

    for h in hits:
        print(h)
    print('scanned %d text files; denylist entries %d; hits %d' % (scanned, len(denylist), len(hits)))
    return 1 if hits else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
