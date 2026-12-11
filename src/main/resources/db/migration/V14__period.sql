-- A sheet's periods: a name, unique on the sheet without regard to case (stored trimmed), and a
-- from and to date, both inclusive, from on or before to. No two periods on a sheet overlap (the
-- server checks this under the sheet's lock). A claim belongs to the period whose dates contain
-- its date, or to none. Listed by from-date.
CREATE TABLE period (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(200) NOT NULL,
    name_key  VARCHAR(200) GENERATED ALWAYS AS (LOWER(name)),
    from_date DATE         NOT NULL,
    to_date   DATE         NOT NULL,
    CHECK (from_date <= to_date),
    CONSTRAINT period_name_unique UNIQUE (sheet_id, name_key)
);
CREATE INDEX period_sheet ON period (sheet_id, from_date);
