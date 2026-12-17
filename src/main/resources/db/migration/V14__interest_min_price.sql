-- V14: a minimum asking price in the interest profile (INTEREST_LAND_MIN_PRICE_CZK; configured for
-- plots only, but the column belongs to every profile row). Null = no minimum. An unknown price
-- never excludes a row, as with max_price_czk.

alter table interest_profile add column min_price_czk bigint;

alter table interest_profile add constraint interest_profile_min_price_ck
  check (min_price_czk is null
         or (min_price_czk > 0 and (max_price_czk is null or min_price_czk <= max_price_czk)));
