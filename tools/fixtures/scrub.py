#!/usr/bin/env python3
"""Turn saved probe pages into scrubbed parser-test fixtures.

usage: python -I tools/fixtures/scrub.py --src <probe-root> --out src/test/resources/fixtures
                                         --manifest <file outside the repo> [--report <file outside the repo>]

* Stdlib only. Run with `python -I`; never run it from inside the data directories.
* The --manifest file lists which saved responses become fixtures (see load_manifest). Paths are relative to --src.
* Every body is decoded as UTF-8 with surrogateescape, so bytes we do not touch stay identical.
* Each fixture <stem>.<ext> gets a sidecar <stem>.headers: the HTTP status line plus only
  Content-Type, Location, Last-Modified and X-Robots-Tag (LF line endings). Redirect fixtures are
  headers-only.
* Rules are generic: personal names are discovered from page structure (broker blocks, seller
  links, JSON user blocks) and then replaced; no real name is written in this file.
* --report writes what was replaced, including the real values, so it must point outside the repo.
"""
import argparse
import html
import json
import os
import re
import sys
import urllib.parse

NAME_PH = 'Makléř Anonym'           # broker / person placeholder
SELLER_PH = 'Prodejce'              # bazos seller placeholder
EMAIL_PH_LOCAL, EMAIL_PH_DOMAIN = 'info', 'example.invalid'
EMAIL_PH = EMAIL_PH_LOCAL + '@' + EMAIL_PH_DOMAIN
PHOTO_PH = '/x.jpg'
KEEP_HEADERS = ('content-type', 'location', 'last-modified', 'x-robots-tag')
SRE_LIST_LIMIT = 40

# The saved-response table is NOT kept in the repo: it names private probe paths and real
# listing IDs. Pass it at run time with --manifest <file outside the repo>, one entry per line,
# tab-separated, '#' comments allowed:
#   source<TAB>path relative to --src<TAB>fixture name<TAB>kind<TAB>header block
#   kind: page = body + .headers, headers = .headers only, sreality-list = trimmed JSON list
#   header block: which response of a saved redirect chain to keep (-1 = last, 0 = first)
# Example line (placeholders only):
#   idnes<TAB>probe/idnes/list_a.html<TAB>list_a.html<TAB>page<TAB>-1
FILES = []


def load_manifest(path):
    entries = []
    with open(path, encoding='utf-8') as fh:
        for n, line in enumerate(fh, 1):
            line = line.rstrip('\n')
            if not line.strip() or line.lstrip().startswith('#'):
                continue
            parts = line.split('\t')
            if len(parts) != 5 or parts[3] not in ('page', 'headers', 'sreality-list'):
                raise SystemExit('manifest line %d: expected 5 tab-separated fields' % n)
            entries.append((parts[0], parts[1], parts[2], parts[3], int(parts[4])))
    return entries


NEVER_COPY = re.compile(r'(?i)(cookies|jar)[^/\\]*\.txt$|requests\.log$|\.jsonl$|web_[^/\\]*\.html$|sitemap|\.pdf$')


# ---------------------------------------------------------------- shared state (consistent mapping)
class State:
    def __init__(self):
        self.phones = {}      # 9-digit core -> fake core
        self.idnes_acc = {}   # real account hex -> fake hex
        self.bazos_user = {}  # real user_id -> fake
        self.bazos_phone = {}  # real phone_id -> fake
        self.log = []         # (file, rule, before, after) - real values, report only
        self.names = set()    # discovered personal names (report only)

    def fake_phone_core(self, core):
        if core.startswith('0000000'):
            return core
        if core not in self.phones:
            n = len(self.phones) + 1
            if n > 99:
                raise SystemExit('more than 99 distinct phones; placeholder +420 000 000 0NN exhausted')
            self.phones[core] = '0000000%02d' % n
        return self.phones[core]

    def fake_phone(self, digits):
        core = self.fake_phone_core(digits[-9:])
        return '+420 %s %s %s' % (core[0:3], core[3:6], core[6:9])


ST = State()
CUR = {'file': None}


def note(rule, before, after):
    ST.log.append((CUR['file'], rule, before, after))


# ---------------------------------------------------------------- generic text rules (every file)
SEP = r'(?:[ \u00a0.\-]|\\u00a0|&nbsp;)'
PHONE_PATTERNS = [
    # +420 / +421 / 00420 with 9 digits, grouped or not
    ('phone-intl', re.compile(r'(?<![\w+])(?:\+|00)\s?42[01]' + SEP + r'?\d{3}' + SEP + r'?\d{3}' + SEP + r'?\d{3}(?!\d)')),
    # 3-3-3 grouped national number, not part of a longer digit group and not a price
    ('phone-local', re.compile(r'(?<![\w.,/+\-])(?<!\d[ \u00a0.])[2-9]\d{2}' + SEP + r'\d{3}' + SEP + r'\d{3}'
                               r'(?!\d)(?![ \u00a0.\-]\d)(?!\s?(?:Kč|Kc|CZK|EUR|€|,-|m²|m2))')),
    # ungrouped Czech mobile number (60x, 70x, 72x-79x) outside URLs, IDs and JSON numbers
    ('phone-mobile', re.compile(r'(?<![\w/=.:#%&?+\-\[,])(?:60[1-8]|70[2-5]|7[2-9]\d)\d{6}(?![\w])')),
    # Slovak national mobile 09xx xxx xxx
    ('phone-sk', re.compile(r'(?<![\w+])09\d{2}' + SEP + r'?\d{3}' + SEP + r'?\d{3}(?!\d)')),
]
PHONE_CONTEXT = re.compile(r'(?i)\b(tel|telefon|mobil|mob|volejte|volat|kontakt)(\w*\.?:?\s{0,3})((?:\+\s?42[01])?(?:[ \u00a0./\-]?\d){9})(?!\d)')
TEL_LINK = re.compile(r'(?i)tel:([+\d][\d \u00a0().\-/]*\d)')
MAILTO = re.compile(r'(?i)mailto:([^"\'\s<>?&]+)')
EMAIL = re.compile(r'([A-Za-z0-9._%+\-]+)(@|&#64;|&#x40;|%40|\\u0040)([A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.([A-Za-z]{2,}))')
FILE_TLDS = {'png', 'jpg', 'jpeg', 'gif', 'svg', 'webp', 'js', 'css', 'woff', 'woff2', 'ico', 'avif'}
ENT_RUN = re.compile(r'(?:&#(?:\d+|[xX][0-9a-fA-F]+);){4,}')


def digits_of(s):
    return re.sub(r'\D', '', s.replace('\\u00a0', ' ').replace('&nbsp;', ' '))


def scrub_phones(text):
    def tel(m):
        d = digits_of(m.group(1))
        if len(d) < 9:
            return m.group(0)
        new = 'tel:' + ST.fake_phone(d)
        if new != m.group(0):
            note('tel-link', m.group(0), new)
        return new
    text = TEL_LINK.sub(tel, text)

    def ctx(m):
        d = digits_of(m.group(3))
        if d[-9:].startswith('0000000'):
            return m.group(0)
        new = m.group(1) + m.group(2) + ST.fake_phone(d)
        note('phone-context', m.group(0), new)
        return new
    text = PHONE_CONTEXT.sub(ctx, text)
    for rule, rx in PHONE_PATTERNS:
        def rep(m, rule=rule):
            d = digits_of(m.group(0))
            if d[-9:].startswith('0000000'):
                return m.group(0)
            new = ST.fake_phone(d)
            a, b = max(0, m.start() - 40), m.end() + 20
            note(rule, m.string[a:b], new)
            return new
        text = rx.sub(rep, text)
    return text


def scrub_emails(text):
    def mailto(m):
        if m.group(1).lower() == EMAIL_PH:
            return m.group(0)
        note('mailto', m.group(0), 'mailto:' + EMAIL_PH)
        return 'mailto:' + EMAIL_PH
    text = MAILTO.sub(mailto, text)

    def em(m):
        if m.group(4).lower() in FILE_TLDS or m.group(3).lower() == EMAIL_PH_DOMAIN:
            return m.group(0)
        new = EMAIL_PH_LOCAL + m.group(2) + EMAIL_PH_DOMAIN
        note('email', m.group(0), new)
        return new
    return EMAIL.sub(em, text)


def scrub_generic(text):
    def ent(m):
        dec = html.unescape(m.group(0))
        new = scrub_phones(scrub_emails(dec))
        if new == dec:
            return m.group(0)
        note('entity-run', dec, new)
        return html.escape(new, quote=True)
    text = ENT_RUN.sub(ent, text)
    text = scrub_emails(text)
    return scrub_phones(text)


# ---------------------------------------------------------------- person-name helpers
COMPANY_RX = re.compile(r"(?i)s\.\s?r\.\s?o|spol\.|\ba\.\s?s\.|\bv\.\s?o\.\s?s|\bk\.\s?s\.|\bz\.\s?s\.|o\.\s?p\.\s?s|realit|reality|makl|"
                        r"group|holding|develop|invest|estate|century|re/?max|financ|consult|agent|kancel|servis|service|"
                        r"propert|home|bydlen|nemovit|\bRK\b|&|[0-9@/]")
TITLES = {'ing', 'bc', 'mgr', 'mba', 'judr', 'phdr', 'rndr', 'mudr', 'ph.d', 'phd', 'dis', 'doc', 'prof', 'dipl', 'ing.arch',
          'paedr', 'mvdr', 'llm', 'bba', 'msc', 'bsc'}
NAME_TOKEN = re.compile(r"^[A-ZÁČĎÉĚÍŇÓŘŠŤÚŮÝŽÄÖÜ][a-záčďéěíňóřšťúůýžäöüß'’\-]+$")
SEGMENT_SPLIT = re.compile(r'\s+[-–|]\s+|,\s+')


def norm_ws(s):
    return re.sub(r'\s+', ' ', s.replace('\u00a0', ' ').replace('\u200d', '')).strip()


def strip_titles(name):
    toks = [t for t in norm_ws(name).replace(',', ' ').split(' ') if t]
    return ' '.join(t for t in toks if t.lower().rstrip('.') not in TITLES)


def looks_like_person(s):
    s = norm_ws(s)
    if not s or COMPANY_RX.search(s):
        return False
    core = strip_titles(s).split(' ')
    return 2 <= len(core) <= 4 and all(NAME_TOKEN.match(t) for t in core)


def person_parts(label):
    """Person names inside a brand/seller label: the whole label or ' - '-separated segments."""
    label = norm_ws(label)
    if looks_like_person(label):
        return [label]
    return [seg for seg in SEGMENT_SPLIT.split(label) if looks_like_person(seg)]


def name_variants(name):
    name = norm_ws(name)
    out = {name}
    bare = strip_titles(name)
    if len(bare.split(' ')) >= 2:
        out.add(bare)
    for v in list(out):
        out.add(html.escape(v, quote=True))
        out.add(html.escape(v, quote=False))
    return sorted(out, key=len, reverse=True)


def replace_names(text, names, placeholder):
    for name in sorted(names, key=len, reverse=True):
        ST.names.add(name)
        for v in name_variants(name):
            if v and v in text:
                note('name', v, placeholder)
                text = text.replace(v, placeholder)
            # names broken over whitespace/newlines inside markup
            rx = re.compile(r'(?<![\w])' + r'\s+'.join(re.escape(t) for t in v.split(' ')) + r'(?![\w])')
            text = rx.sub(placeholder, text)
    return text


def tag_text(fragment):
    return norm_ws(html.unescape(re.sub(r'<[^>]+>', ' ', fragment)))


def blank_portraits(text, needle):
    """<img> whose alt mentions the placeholder: point src / data-src at PHOTO_PH."""
    def img(m):
        tag = m.group(0)
        alt = re.search(r'\balt="([^"]*)"', tag)
        if not alt or needle not in alt.group(1):
            return tag
        return re.sub(r'\b((?:data-)?src)="[^"]*"', lambda a: '%s="%s"' % (a.group(1), PHOTO_PH), tag)
    return re.sub(r'<img\b[^>]*>', img, text)


# ---------------------------------------------------------------- idnes
def scrub_idnes(text):
    names = set()
    for frag in re.findall(r'class="b-author__title[^"]*"[^>]*>(.*?)</h2>', text, re.S):
        names.add(tag_text(frag))
    for alt in re.findall(r'class="region-specialist__img"[^>]*?alt="([^"]*)"', text, re.S):
        names.add(re.sub(r'^Makléř\s+', '', html.unescape(alt)))
    for frag in re.findall(r'<div class="region-specialist.*?</div>', text, re.S):
        for p in re.findall(r'<p class="color-grey[^"]*">(.*?)</p>', frag, re.S):
            names.add(tag_text(p).split(',')[0])
    for frag in re.findall(r'class="[^"]*\b(?:b-author__avatar|b-sticky__btn-img)[^"]*".*?</(?:div|span)>', text, re.S):
        names.update(html.unescape(a) for a in re.findall(r'\balt="([^"]*)"', frag))
    labels = [html.unescape(b) for b in re.findall(r'data-brand="([^"]*)"', text)]
    labels += [json.loads('"%s"' % b) for b in re.findall(r'"listing_brand"\s*:\s*"((?:[^"\\]|\\.)*)"', text)]
    labels += [html.unescape(b) for b in re.findall(r'eventLabel&quot;:&quot;(.*?)&quot;', text)]
    for label in labels:
        names.update(person_parts(label))
    names = {n for n in (norm_ws(x) for x in names) if n and n != NAME_PH and len(strip_titles(n).split(' ')) >= 2}
    text = replace_names(text, names, NAME_PH)
    text = re.sub(r'(/makler/detail/)([^/"\s]+)(/)', lambda m: m.group(1) + 'anonym' + m.group(3), text)
    text = re.sub(r'(class="region-specialist__img"\s+src=")[^"]*(")', r'\g<1>' + PHOTO_PH + r'\g<2>', text)
    text = blank_portraits(text, NAME_PH)
    for acc in re.findall(r'account\.([0-9a-f]{24})', text):
        if acc not in ST.idnes_acc:
            ST.idnes_acc[acc] = 'acc0%020x' % (len(ST.idnes_acc) + 1)
    for real, fake in ST.idnes_acc.items():
        if real in text:
            note('idnes-account', real, fake)
            text = text.replace(real, fake)
    return text


# ---------------------------------------------------------------- RE/MAX
def scrub_remax(text):
    names, slugs = set(), set()
    for blk in re.findall(r'<div class="pd-sidebar__agent-info.*?(?=<div class="pd-sidebar__contact-form|$)', text, re.S):
        for frag in re.findall(r'<strong>(.*?)</strong>', blk, re.S):
            names.add(tag_text(frag))
        names.update(html.unescape(a) for a in re.findall(r'\balt="([^"]*)"', blk))
        slugs.update(re.findall(r'remax-czech\.cz/reality/([a-z0-9\-]+/[a-z0-9\-]+)/', blk))
    names = {n for n in names if looks_like_person(n)}
    slugs = {s for s in slugs if not s.startswith('detail/')}
    text = replace_names(text, names, NAME_PH)
    for s in slugs:
        office, agent = s.split('/')
        note('remax-agent-slug', s, office + '/anonym')
        text = text.replace('/reality/%s/%s/' % (office, agent), '/reality/%s/anonym/' % office)
    text = re.sub(r'https?://[^"\'\s()]*?/uzivatele/[^"\'\s()]+', PHOTO_PH, text)
    return blank_portraits(text, NAME_PH)


# ---------------------------------------------------------------- bazos
RATING = re.compile(r"odeslatakci\('rating','(\d+)','(\d+)','([^']*)'\)")


def bazos_user(uid):
    if uid == '0':
        return uid
    return ST.bazos_user.setdefault(uid, str(99000000 + len(ST.bazos_user) + 1))


def bazos_phone(pid):
    if pid == '0':
        return pid
    return ST.bazos_phone.setdefault(pid, str(98000000 + len(ST.bazos_phone) + 1))


def bazos_rating(m):
    """odeslatakci('rating','<user_id>','<phone_id>','<seller label>'): map both IDs, drop the label."""
    ST.names.add(urllib.parse.unquote_plus(m.group(3)))
    new = "odeslatakci('rating','%s','%s','%s')" % (bazos_user(m.group(1)), bazos_phone(m.group(2)), SELLER_PH)
    note('bazos-rating', m.group(0), new)
    return new


def scrub_bazos(text):
    # Per chunk (the main ad of a detail page, then each card): replace the rating calls, then the
    # seller's own name or surname where it appears in the text of that same ad.
    parts = re.split(r'(?=<div class="inzeraty inzeratyflex">)', text)
    for i, chunk in enumerate(parts):
        labels = {urllib.parse.unquote_plus(m.group(3)) for m in RATING.finditer(chunk)}
        chunk = RATING.sub(bazos_rating, chunk)
        for label in labels:
            for person in person_parts(label):
                chunk = replace_names(chunk, {person}, SELLER_PH)
                surname = strip_titles(person).split(' ')[-1]
                if len(surname) >= 4:
                    rx = re.compile(r'(?<![\w])' + re.escape(surname) + r'(?![\w])')
                    for m in rx.finditer(chunk):
                        note('bazos-own-surname', chunk[max(0, m.start() - 40): m.end() + 20], SELLER_PH)
                    chunk = rx.sub(SELLER_PH, chunk)
        parts[i] = chunk
    text = ''.join(parts)
    text = re.sub(r'idphone=(\d+)', lambda m: 'idphone=' + bazos_phone(m.group(1)), text)
    # "Jméno:" row: the visible seller label
    text = re.sub(r"(Jméno:(?:(?!</tr>).)*?odeslatakci\('rating'[^>]*>)((?:(?!</tr>).)*?)(</span>)",
                  lambda m: (note('bazos-jmeno', m.group(2), SELLER_PH) or m.group(1) + SELLER_PH + m.group(3)),
                  text, flags=re.S)
    return text


# ---------------------------------------------------------------- bezrealitky (__NEXT_DATA__)
PERSON_KEY = re.compile(r'(?i)^(?:.*(?:phone|e-?mail|contact|owner(?!ship)|firstname|lastname|surname|fullname|username|'
                        r'brokername|agentname|sellername|personname).*|name)$')
PERSON_PARENT = re.compile(r'(?i)user|owner(?!ship)|contact|broker|agent|seller|person')


def personal_json_values(node, parent='', out=None):
    """(key, value) pairs in a JSON tree that hold personal data: contact-ish keys, or a `name`
    directly inside a user/owner/contact/broker/agent/seller object."""
    out = [] if out is None else out
    if isinstance(node, dict):
        tn = str(node.get('__typename', ''))
        for k, v in node.items():
            if isinstance(v, (dict, list)):
                personal_json_values(v, k, out)
            elif isinstance(v, str) and v:
                if k == 'name':
                    if PERSON_PARENT.search(parent) or PERSON_PARENT.search(tn):
                        out.append((k, v))
                elif PERSON_KEY.match(k) and not k.startswith('__'):
                    out.append((k, v))
    elif isinstance(node, list):
        for v in node:
            personal_json_values(v, parent, out)
    return out


def scrub_bezrealitky(text):
    m = re.search(r'(<script id="__NEXT_DATA__"[^>]*>)(.*?)(</script>)', text, re.S)
    if not m:
        return text
    raw = m.group(2)
    for k, v in personal_json_values(json.loads(raw)):
        ph = EMAIL_PH if 'mail' in k.lower() else NAME_PH
        for enc in {json.dumps(v, ensure_ascii=False), json.dumps(v)}:
            needle = '"%s":%s' % (k, enc)
            if needle in raw:
                note('bezrealitky-json', needle, ph)
                raw = raw.replace(needle, '"%s":%s' % (k, json.dumps(ph, ensure_ascii=False)))
    json.loads(raw)  # must stay valid
    return text[:m.start(2)] + raw + text[m.end(2):]


# ---------------------------------------------------------------- sreality (JSON)
SRE_SCRUB_KEYS = {'user_name': NAME_PH, 'user_email': EMAIL_PH, 'email': EMAIL_PH, 'contact_name': NAME_PH,
                  'seller_name': NAME_PH, 'broker_name': NAME_PH}


def scrub_sreality_obj(node, parent=''):
    if isinstance(node, dict):
        for k in list(node):
            v = node[k]
            if k == 'user_id' and isinstance(v, int) and v != 0:
                note('sreality-user_id', v, 0)
                node[k] = 0
            elif k in SRE_SCRUB_KEYS and isinstance(v, str) and v:
                ST.names.add(v) if 'name' in k else None
                note('sreality-' + k, v, SRE_SCRUB_KEYS[k])
                node[k] = SRE_SCRUB_KEYS[k]
            elif k in ('user_phones', 'phones') and isinstance(v, list):
                for ph in v:
                    if isinstance(ph, dict) and isinstance(ph.get('phone'), str):
                        new = ST.fake_phone(digits_of(ph['phone']))
                        note('sreality-phone', ph['phone'], new)
                        ph['phone'] = new
            elif k == 'image' and parent in ('user', 'seller') and isinstance(v, str) and v:
                note('sreality-photo', v, PHOTO_PH)
                node[k] = PHOTO_PH
            elif isinstance(v, str):
                node[k] = scrub_generic(v)
            else:
                scrub_sreality_obj(v, k)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            if isinstance(v, str):
                node[i] = scrub_generic(v)
            else:
                scrub_sreality_obj(v, parent)


def sreality_text(raw, trim):
    d = json.loads(raw)
    if trim:
        d['results'] = d['results'][:SRE_LIST_LIMIT]
        d['pagination']['total'] = len(d['results'])
    scrub_sreality_obj(d)
    return json.dumps(d, separators=(',', ':')) + '\n'


# ---------------------------------------------------------------- files
SOURCE_RULES = {'idnes': scrub_idnes, 'remax': scrub_remax, 'bazos': scrub_bazos, 'bezrealitky': scrub_bezrealitky}


def header_blocks(path):
    blocks = []
    for line in open(path, 'rb').read().decode('latin-1').splitlines():
        if line.startswith('HTTP/'):
            blocks.append([line.strip()])
        elif blocks and line.strip():
            blocks[-1].append(line.rstrip())
    return blocks


def sidecar(block):
    keep = [block[0]] + [h for h in block[1:] if h.split(':', 1)[0].strip().lower() in KEEP_HEADERS]
    return ('\n'.join(keep) + '\n').encode('latin-1')


def scrub_body(source, raw):
    text = raw.decode('utf-8', errors='surrogateescape')
    if source in SOURCE_RULES:
        text = SOURCE_RULES[source](text)
    text = scrub_generic(text)
    return text.encode('utf-8', errors='surrogateescape')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', required=True)
    ap.add_argument('--out', required=True)
    ap.add_argument('--report')
    ap.add_argument('--manifest', required=True, help='saved-response table, kept outside the repo')
    a = ap.parse_args()
    written = []
    for source, rel, name, kind, block in load_manifest(a.manifest):
        if NEVER_COPY.search(rel):
            raise SystemExit('refusing to copy ' + rel)
        CUR['file'] = source + '/' + name
        src = os.path.join(a.src, *rel.split('/'))
        dest_dir = os.path.join(a.out, source)
        os.makedirs(dest_dir, exist_ok=True)
        stem = name.rsplit('.', 1)[0] if '.' in name else name
        blocks = header_blocks(src + '.headers')
        if kind == 'headers':
            body = None
        else:
            raw = open(src, 'rb').read()
            if kind == 'sreality-list':
                body = sreality_text(raw.decode('utf-8'), trim=True).encode('utf-8')
            elif source == 'sreality':
                body = sreality_text(raw.decode('utf-8'), trim=False).encode('utf-8')
            else:
                body = scrub_body(source, raw)
            if len(blocks) > 1 and block == -1:
                print('note: %s has %d responses; keeping the last' % (rel, len(blocks)), file=sys.stderr)
        with open(os.path.join(dest_dir, stem + '.headers'), 'wb') as f:
            f.write(sidecar(blocks[block]))
        written.append(os.path.join(source, stem + '.headers'))
        if body is not None:
            with open(os.path.join(dest_dir, name), 'wb') as f:
                f.write(body)
            written.append(os.path.join(source, name))
    counts = {}
    for f, rule, _, _ in ST.log:
        counts.setdefault(f, {}).setdefault(rule, 0)
        counts[f][rule] += 1
    for f in sorted(counts):
        print(f, ' '.join('%s=%d' % kv for kv in sorted(counts[f].items())))
    print('files written: %d; distinct phones: %d; idnes accounts: %d; bazos users/phones: %d/%d'
          % (len(written), len(ST.phones), len(ST.idnes_acc), len(ST.bazos_user), len(ST.bazos_phone)))
    if a.report:
        with open(a.report, 'w', encoding='utf-8') as f:
            json.dump({'log': [list(map(str, x)) for x in ST.log], 'names': sorted(ST.names),
                       'phones': ST.phones, 'idnes_accounts': ST.idnes_acc,
                       'bazos_users': ST.bazos_user, 'bazos_phones': ST.bazos_phone}, f, ensure_ascii=False, indent=1)


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
