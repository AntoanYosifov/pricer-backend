-- When a row was first missing from the seed file. NULL = it is in the file. The API hides marked rows.
-- They are never deleted: price_observation refers to them and can't be rebuilt.
ALTER TABLE product
    ADD COLUMN removed_from_seed_at timestamptz;

ALTER TABLE retailer_product
    ADD COLUMN removed_from_seed_at timestamptz;
