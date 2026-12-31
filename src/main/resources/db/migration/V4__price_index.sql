-- The national consumer price index from Statistik Austria, one series per official food group.
-- Unlike price_observation, both tables can be downloaded again at any time: each import replaces them whole.
CREATE TABLE price_index_group
(
    id         uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    code       text        NOT NULL, -- COICOP 2018 without dots, leading zero included: '01152'
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT uq_price_index_group_code UNIQUE (code)
);

CREATE TABLE price_index
(
    id                   uuid PRIMARY KEY        DEFAULT gen_random_uuid(),
    price_index_group_id uuid           NOT NULL,
    month                date           NOT NULL, -- first day of the month
    index_value          numeric(10, 5) NOT NULL, -- 2020 = 100, not a price in euros
    created_at           timestamptz    NOT NULL DEFAULT now(),

    CONSTRAINT fk_price_index_group FOREIGN KEY (price_index_group_id) REFERENCES price_index_group (id),
    -- Also serves "one group's months in order".
    CONSTRAINT uq_price_index_group_month UNIQUE (price_index_group_id, month),
    CONSTRAINT ck_price_index_month_first_day CHECK (extract(day FROM month) = 1),
    CONSTRAINT ck_price_index_value_positive CHECK (index_value > 0)
);

-- The group a product belongs to. No foreign key: products are seeded before the first import, and an import replaces
-- the groups. The import warns about a code that has no values.
ALTER TABLE product
    ADD COLUMN price_index_code text;
