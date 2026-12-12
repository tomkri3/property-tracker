-- V11: bargain quality (phase 3). bargain_profile gets the price floor of houses (BARGAIN_HOUSE_MIN_PRICE_CZK;
-- the application overwrites it on every startup): a house, cottage included, priced below it is
-- no bargain (R__70). The red flags come from the repeatable view v_property_flags (R__65).
-- (V10 is left to another branch.)

alter table bargain_profile
  add column house_min_price_czk bigint not null default 1000000;

alter table bargain_profile
  add constraint bargain_profile_house_min_ck check (house_min_price_czk >= 0);

comment on column bargain_profile.house_min_price_czk is
  'A house (cottage too) priced below this many CZK is no bargain and no comparable.';
