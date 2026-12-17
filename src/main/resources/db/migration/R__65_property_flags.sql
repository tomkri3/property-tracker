-- R__65: red flags and renovation state of a property, detected in the listing texts (phase 3,
-- bargain quality). Repeatable: Flyway reapplies it whenever it changes. Reads tables only
-- (listing, listing_detail), no grants and no role names. It sorts before R__70, which reads it:
-- create or replace, so v_bargain stays valid; a change of its columns needs R__70 to be touched
-- too (new columns only at the end).
--
-- One row per property that has a listing (any status). The text of a property is the title and
-- the description of ALL its listings. Matching runs on the text with the diacritics removed and
-- lower-cased, so "Dražba", "drazba" and "DRAŽBA" are the same. Phrases that deny the problem
-- ("bez exekucí", "bez věcných břemen", "nezatíženo věcným břemenem", "žádné ...", "není ...",
-- "nejsou evidovány v registru exekucí") are removed
-- before the flags are looked for.
--   flag_share: the SOLD OBJECT is a share: "prodej podílu", "prodej spoluvlastnického podílu",
--     "prodej id. 1/2", "prodej 1/2 domu", or podíl / id. / ideální / spoluvlastnický followed
--     within a short span by a simple fraction (numerator 1-99, denominator 1-99): "spoluvlastnický
--     podíl o velikosti 1/2 na rodinném domě", "1/6 vlastnického podílu", "ideální ½" (a vulgar
--     fraction counts too). NOT a share: "podíl na společných částech", "spoluvlastnický podíl na
--     pozemku", fractions like 4521/123456 (the usual flat listing: the common parts belong to
--     the flat), "ideální volba" (ideal = perfect), and a share of land, road, garden or common
--     parts that comes with the sale ("podíl 1/3 na příjezdové cestě") unless the text says
--     "prodej podílu".
--   flag_demolition: demolice, k demolici, ruina, zbourání, zboření (not "demoliční práce"; not
--     "není určen k demolici" and the other denials below).
--   flag_auction: dražba, exekuce, insolvence.
--   flag_lifelong_tenancy: dožití, doživotní užívání / bydlení / právo / břemeno, služebnost
--     bydlení / užívání, věcné břemeno bydlení / doživotní (not "doživotní záruka").
--   flag_easement: věcné břemeno (any).
--   flag_rental: a title (of any listing of the property) says pronájem / k pronájmu / pronajmu
--     and does not say prodej / prodám / prodeji: a rental listed as a sale. Conservative: the
--     description never counts.
--   renovation: 'NEEDS' (k [celkové] rekonstrukci, před rekonstrukcí, nutná rekonstrukce,
--     vyžaduje rekonstrukci, ve špatném [technickém] stavu, původní stav) or 'DONE' (po [celkové]
--     rekonstrukci, zrekonstruovaný, rekonstruovaný not preceded by "k ", nově zrekonstruovaný);
--     the phrase that comes first in the text (titles first) wins when both are present; null
--     when neither. It is information only: it never hides a bargain.
--   flags: the names of the flags that are set, in the order SHARE, DEMOLITION, AUCTION,
--     LIFELONG_TENANCY, EASEMENT, RENTAL; flagged: flags is not empty.
create or replace view v_property_flags as
with t as (
  select
    l.property_id,
    -- titles first, then descriptions; one text per property, diacritics folded, lower-cased
    lower(translate(
      string_agg(coalesce(l.title, '') || ' . ' || coalesce(d.description_text, ''), ' . '
                 order by l.id),
      'ÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž', 'ACDEEINORSTUUYZacdeeinorstuuyz'))    as txt,
    lower(translate(
      string_agg(coalesce(l.title, ''), ' . ' order by l.id),
      'ÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž', 'ACDEEINORSTUUYZacdeeinorstuuyz'))    as titles,
    bool_or(lower(translate(coalesce(l.title, ''),
              'ÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž', 'ACDEEINORSTUUYZacdeeinorstuuyz'))
              ~ '(\mpronajem|\mpronajm|\mk pronajmu)'
            and lower(translate(coalesce(l.title, ''),
              'ÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž', 'ACDEEINORSTUUYZacdeeinorstuuyz'))
              !~ '\m(prodej|prodam|prodeji)')                                 as rental_title
  from listing l
  left join listing_detail d on d.listing_id = l.id
  where l.property_id is not null
  group by l.property_id
),
c as (
  select
    t.property_id,
    t.rental_title,
    -- denials removed: "bez (nutnosti) demolice", "bez věcných břemen", "žádné exekuce" ...
    regexp_replace(t.txt,
      '\m(bez|zadn\w+|nezatizen\w*|neni|nema\w*|nejsou|nebyl\w*)\s+(\w+\s+){0,4}?(exekuc|insolvenc|drazb|demolic|ruin|vecn\w+\s+brem|sluzebnost)\w*',
      ' ', 'g')                                                               as x,
    t.txt                                                                     as full_txt
  from t
),
f as (
  select
    c.property_id,
    c.full_txt,
    c.rental_title as flag_rental,
    (c.x ~ '\mprodej\w*\s+(spoluvlastnick\w+\s+|ideal\w+\s+)*podil'
     or c.x ~ '\mprodej\w*\s+(id\.?|ideal\w+)\s*(\d|podil)'
     or c.x ~ '\mprodej\w*\s+(id\.?\s*)?(?:\m[1-9]\d?/\d{1,2}\M|[½⅓⅔¼¾])'
     or c.x ~ '(\mid\.?|\mpodil\w*|\mvlastnick\w*|\mspoluvlastnick\w*)(?:(?!spolecn|pozemk|pozemc)[^.;|]){0,25}?(?:\m[1-9]\d?/\d{1,2}\M|[½⅓⅔¼¾])(?!\s*(?:na\s+)?(?:\w+\s+){0,2}(?:spolecn|pozemk|pozemc|prijezd|cest|komunikac|parcel|zahrad|garaz|studn))'
     or c.x ~ '\mideal\w*\s+(podil\w*\s+)?(?:\m[1-9]\d?/\d{1,2}\M|[½⅓⅔¼¾])(?!\s*(?:na\s+)?(?:\w+\s+){0,2}(?:spolecn|pozemk|pozemc|prijezd|cest|komunikac|parcel|zahrad|garaz|studn))'
     or c.x ~ '(?:\m[1-9]\d?/\d{1,2}\M|[½⅓⅔¼¾])\s+((ideal|vlastnick|spoluvlastnick)\w*\s+)*podil\w*(?!\s+na\s+(\w+\s+){0,2}(spolecn|pozemk|pozemc|prijezd|cest|komunikac|parcel|zahrad|garaz|studn))'
    )                                                                         as flag_share,
    (c.x ~ '(demolic(?!ni)|\mruin|zbouran|zbourat|zboren)')                         as flag_demolition,
    (c.x ~ '(\mdrazb|\mexekuc|\minsolvenc)')                                  as flag_auction,
    (c.x ~ '(\mdozivi\M|\mdozivotn\w*\s+(\w+\s+)?(uzivan|bydlen|pravo|brem)|\mpravo\s+doziv|sluzebnost\w*\s+(bydlen|uzivan)|vecn\w+\s+brem\w*\s+(bydlen|doziv|uzivan))')
                                                                              as flag_lifelong_tenancy,
    (c.x ~ 'vecn\w+\s+brem')                                                  as flag_easement
  from c
),
n as (
  select
    f.*,
    -- first position of each renovation phrase (length of the text before it), null when absent
    nullif(length(regexp_replace(f.full_txt,
      '(\mk\s+(\w+\s+)?rekonstrukc|\mpred\s+(\w+\s+)?rekonstrukc|\mnutn\w+\s+(\w+\s+)?rekonstrukc|\mvyzaduje\s+(\w+\s+)?rekonstrukc|\mve\s+spatnem\s+(\w+\s+)?stavu|\mpuvodn\w+\s+stav).*$',
      '')), length(f.full_txt))
      as needs_pos,
    nullif(length(regexp_replace(f.full_txt,
      '(\mpo\s+(\w+\s+){0,2}rekonstrukc|zrekonstruovan|(?<!k )\mrekonstruovan).*$',
      '')), length(f.full_txt))
      as done_pos
  from f
)
select
  n.property_id,
  n.flag_share,
  n.flag_demolition,
  n.flag_auction,
  n.flag_lifelong_tenancy,
  n.flag_easement,
  n.flag_rental,
  case when n.needs_pos is not null and (n.done_pos is null or n.needs_pos <= n.done_pos)
         then 'NEEDS'
       when n.done_pos is not null then 'DONE' end                            as renovation,
  array_remove(array[
    case when n.flag_share then 'SHARE' end,
    case when n.flag_demolition then 'DEMOLITION' end,
    case when n.flag_auction then 'AUCTION' end,
    case when n.flag_lifelong_tenancy then 'LIFELONG_TENANCY' end,
    case when n.flag_easement then 'EASEMENT' end,
    case when n.flag_rental then 'RENTAL' end], null)                         as flags,
  (n.flag_share or n.flag_demolition or n.flag_auction or n.flag_lifelong_tenancy
   or n.flag_easement or n.flag_rental)                                       as flagged
from n;

comment on view v_property_flags is
  'Red flags (share sale, demolition, auction, lifelong tenancy, easement, rental) and renovation state (NEEDS / DONE / null) of a property, from the titles and descriptions of its listings.';
