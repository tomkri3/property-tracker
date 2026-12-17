#!/usr/bin/env python3
"""Check scrubbed fixtures for personal data.

usage: python -I tools/fixtures/check_pii.py <fixtures dir> [--denylist <file outside the repo>] [--suspects]

1. Generic patterns: e-mail addresses and Czech/Slovak phone numbers, in the raw text, in the
   HTML-entity-decoded text, in the URL-decoded text and (for .json) in the decoded JSON strings.
   Allowed: the domain example.invalid and the placeholders +420 000 000 0NN.
2. Denylist: real values collected from the original pages (never commit that file). One entry per
   line, "<type><TAB><value>", type is one of name, surname, email, phone, slug, id.
3. Structural checks: every bazos rating call carries the seller placeholder, every sreality
   user_id is 0.
4. --suspects: capitalised first-name + surname pairs near broker/seller markers. These are not
   findings; review them by hand.

5. Synthetic test data (Java test sources only, never fixtures): redactor tests need phone numbers
   and e-mail addresses to redact. Those listed in SYNTHETIC_PHONES / SYNTHETIC_EMAIL_PARTS below are
   invented, are accepted in ``*.java`` files and nowhere else. Add a number there (and use it only
   in tests) rather than inventing a new real-looking one. The structural checks (3) skip ``*.java``.
   ``python -I tools/fixtures/check_pii.py src/test`` reports 0 findings.

Exit status 1 if there is at least one finding.
"""
import argparse
import html
import json
import os
import re
import sys
import unicodedata
import urllib.parse

ALLOWED_EMAIL_DOMAIN = 'example.invalid'
PLACEHOLDER_CORE = re.compile(r'^0000000\d\d$')
SEP = r'(?:[ \u00a0.\-]|\\u00a0|&nbsp;)'
PHONE_PATTERNS = [
    ('phone-intl', re.compile(r'(?<![\w+])(?:\+|00)\s?42[01]' + SEP + r'?\d{3}' + SEP + r'?\d{3}' + SEP + r'?\d{3}(?!\d)')),
    ('phone-local', re.compile(r'(?<![\w.,/+\-])(?<!\d[ \u00a0.])[2-9]\d{2}' + SEP + r'\d{3}' + SEP + r'\d{3}'
                               r'(?!\d)(?![ \u00a0.\-]\d)(?!\s?(?:Kč|Kc|CZK|EUR|€|,-|m²|m2))')),
    ('phone-mobile', re.compile(r'(?<![\w/=.:#%&?+\-\[,])(?:60[1-8]|70[2-5]|7[2-9]\d)\d{6}(?![\w])')),
    ('phone-sk', re.compile(r'(?<![\w+])09\d{2}' + SEP + r'?\d{3}' + SEP + r'?\d{3}(?!\d)')),
    ('phone-context', re.compile(r'(?i)\b(?:tel|telefon|mobil|mob|volejte|volat|kontakt)\w*\.?:?\s{0,3}'
                                 r'((?:\+\s?42[01])?(?:[ \u00a0./\-]?\d){9})(?!\d)')),
    ('tel-link', re.compile(r'(?i)tel:([+\d][\d \u00a0().\-/]*\d)')),
]
EMAIL = re.compile(r'([A-Za-z0-9._%+\-]+)(?:@|&#64;|&#x40;|%40|\\u0040)([A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.([A-Za-z]{2,}))')
FILE_TLDS = {'png', 'jpg', 'jpeg', 'gif', 'svg', 'webp', 'js', 'css', 'woff', 'woff2', 'ico', 'avif'}
# Invented values used by the redactor tests (see the docstring, item 5): 9 digits without prefix.
SYNTHETIC_PHONES = {
    '603123456', '777123456', '903123456', '596123456', '777654321', '777888999', '723456789',
}
# E-mail addresses (decoded, lower case) of the redactor tests contain one of these.
SYNTHETIC_EMAIL_PARTS = (
    'jan.novak@', 'jan.novak+reality@', 'jan.vzorek@', 'j.vzorek@', 'rv@example.cz', 'a.b@example.cz',
    'info@example.org', 'someone@example.org', 'other@example.org',
)
RATING = re.compile(r"odeslatakci\('rating','(\d+)','(\d+)','([^']*)'\)")
SELLER_PLACEHOLDER = 'Prodejce'
NAME_PLACEHOLDERS = {'Makléř Anonym', 'Prodejce'}

UP = 'A-ZÁČĎÉĚÍŇÓŘŠŤÚŮÝŽ'
LO = 'a-záčďéěíňóřšťúůýž'
PAIR = re.compile(r'(?<![\w])([%s][%s]{1,20})\s+([%s][%s]{2,25})(?![\w])' % (UP, LO, UP, LO))
MARKER = re.compile(r'(?i)makl[eé]ř|makler|kontakt|prodejce|inzerent|volejte|\btel\b|telefon|e-?mail|jméno|majitel|'
                    r'zprostředk|\bagent|\bRK\b|specialist|broker|autor')


def digits(s):
    return re.sub(r'\D', '', s.replace('\\u00a0', ' ').replace('&nbsp;', ' '))


def fold(s):
    return ''.join(c for c in unicodedata.normalize('NFKD', s) if not unicodedata.combining(c))


def json_strings(node, out):
    if isinstance(node, dict):
        for v in node.values():
            json_strings(v, out)
    elif isinstance(node, list):
        for v in node:
            json_strings(v, out)
    elif isinstance(node, str):
        out.append(node)
    return out


def views(path, text):
    out = [('raw', text)]
    un = html.unescape(text)
    if un != text:
        out.append(('html-decoded', un))
    try:
        uq = urllib.parse.unquote(text)
        if uq != text:
            out.append(('url-decoded', uq))
    except Exception:
        pass
    if path.endswith('.json'):
        try:
            out.append(('json-strings', '\n'.join(json_strings(json.loads(text), []))))
        except ValueError:
            pass
    return out


DENY_KINDS = {
    # kind: (pattern for one value, left boundary, right boundary, flags, normaliser of a match)
    'name': (lambda v: r'[\s\u00a0]+'.join(re.escape(t) for t in v.split()), r'(?<![\w])', r'(?![\w])', re.I,
             lambda s: ' '.join(s.lower().split())),
    'surname': (re.escape, r'(?<![\w])', r'(?![\w])', 0, lambda s: s),
    'email': (re.escape, r'(?<![\w.+\-])', r'(?![\w\-])', re.I, lambda s: s.lower()),
    'phone': (lambda v: r'(?:[\s\u00a0./\-]|\\u00a0|&nbsp;)?'.join(digits(v)[-9:]), r'(?<!\d)', r'(?!\d)', 0,
              lambda s: digits(s)[-9:]),
    'slug': (re.escape, r'(?<![\w-])', r'(?![\w-])', re.I, lambda s: s.lower()),
    'id': (re.escape, r'(?<!\d)', r'(?!\d)', 0, lambda s: s),
}


def load_denylist(path):
    """One combined regex per kind: [(kind, regex, normaliser, {normalised value: value})]."""
    values = {}
    for line in open(path, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line or line.startswith('#') or '\t' not in line:
            continue
        kind, value = line.split('\t', 1)
        if kind not in DENY_KINDS:
            raise SystemExit('unknown denylist type: ' + kind)
        if value.strip():
            values.setdefault(kind, set()).add(value.strip())
    out = []
    for kind, vals in sorted(values.items()):
        one, left, right, flags, key = DENY_KINDS[kind]
        alts = sorted({one(v) for v in vals}, key=len, reverse=True)
        rx = re.compile(left + '(?:' + '|'.join(alts) + ')' + right, flags)
        out.append((kind, rx, key, {key(v): v for v in vals}))
    return out


def ctx(text, a, b, width=50):
    return re.sub(r'\s+', ' ', text[max(0, a - width): b + width])


def check_file(path, rel, text, deny, findings, suspects, want_suspects):
    def hit(kind, view, m, value):
        findings.append((rel, kind, view, value, ctx(m.string, m.start(), m.end())))

    seen = set()
    is_test_source = path.endswith('.java')
    for view, t in views(path, text):
        for m in EMAIL.finditer(t):
            if m.group(3).lower() in FILE_TLDS or m.group(2).lower() == ALLOWED_EMAIL_DOMAIN:
                continue
            if is_test_source:
                decoded = html.unescape(urllib.parse.unquote(m.group(0))).lower().replace('&#64;', '@')
                if any(part in decoded for part in SYNTHETIC_EMAIL_PARTS):
                    continue
            if ('email', m.group(0)) not in seen:
                seen.add(('email', m.group(0)))
                hit('email', view, m, m.group(0))
        for kind, rx in PHONE_PATTERNS:
            for m in rx.finditer(t):
                d = digits(m.group(1) if rx.groups else m.group(0))
                if len(d) < 9 or PLACEHOLDER_CORE.match(d[-9:]):
                    continue
                if is_test_source and d[-9:] in SYNTHETIC_PHONES:
                    continue
                if (kind, d) not in seen:
                    seen.add((kind, d))
                    hit(kind, view, m, m.group(0))
        folded = None
        for kind, rx, key, lookup in deny:
            hays = [t]
            if kind == 'slug':
                folded = fold(t) if folded is None else folded
                hays.append(folded)
            for hay in hays:
                for m in rx.finditer(hay):
                    value = lookup.get(key(m.group(0)), m.group(0))
                    if ('deny', kind, value) not in seen:
                        seen.add(('deny', kind, value))
                        hit('denylist-' + kind, view, m, value)
    # structural checks (fixtures only)
    for m in RATING.finditer('' if is_test_source else text):
        if m.group(3) != SELLER_PLACEHOLDER:
            hit('bazos-seller-name', 'raw', m, m.group(3))
    if path.endswith('.json'):
        for m in re.finditer(r'"user_id":\s*(\d+)', text):
            if m.group(1) != '0':
                hit('sreality-user_id', 'raw', m, m.group(1))
    if want_suspects:
        plain = html.unescape(re.sub(r'<(?:script|style)\b.*?</(?:script|style)>', ' ', text, flags=re.S | re.I))
        attrs = ' | '.join(html.unescape(a) for a in re.findall(r'\b(?:alt|title|data-brand)="([^"]*)"', text))
        plain = re.sub(r'<[^>]+>', ' ', plain) + ' | ' + attrs
        if path.endswith('.json'):
            try:
                plain = '\n'.join(json_strings(json.loads(text), []))
            except ValueError:
                pass
        for m in PAIR.finditer(plain):
            pair = m.group(1) + ' ' + m.group(2)
            if pair in NAME_PLACEHOLDERS:
                continue
            window = plain[max(0, m.start() - 80): m.end() + 80]
            if MARKER.search(window):
                suspects.setdefault(pair, set()).add(rel)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('root')
    ap.add_argument('--denylist')
    ap.add_argument('--suspects', action='store_true')
    a = ap.parse_args()
    deny = load_denylist(a.denylist) if a.denylist else []
    findings, suspects, n = [], {}, 0
    for dirpath, _, files in os.walk(a.root):
        for fn in sorted(files):
            path = os.path.join(dirpath, fn)
            rel = os.path.relpath(path, a.root).replace(os.sep, '/')
            text = open(path, 'rb').read().decode('utf-8', errors='surrogateescape')
            check_file(path, rel, text, deny, findings, suspects, a.suspects)
            n += 1
    for rel, kind, view, value, context in findings:
        print('FINDING %s [%s/%s] %r :: %s' % (rel, kind, view, value, context))
    if a.suspects:
        for pair in sorted(suspects):
            print('SUSPECT %-35s %s' % (pair, ', '.join(sorted(suspects[pair]))))
    print('checked %d files, %d denylist entries: %d findings%s'
          % (n, sum(len(entry[3]) for entry in deny), len(findings), ', %d suspect pairs' % len(suspects) if a.suspects else ''))
    return 1 if findings else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
