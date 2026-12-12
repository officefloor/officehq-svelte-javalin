-- Periods of a sheet: a name unique on the sheet and a from and to date, both inclusive. No two
-- periods of a sheet overlap (the server refuses one that would). A claim belongs to the period
-- whose dates contain its date, or to none.
CREATE TABLE period (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(200) NOT NULL,
    from_date DATE         NOT NULL,
    to_date   DATE         NOT NULL,
    CHECK (from_date <= to_date),
    CONSTRAINT period_name_unique UNIQUE (sheet_id, name)
);
CREATE INDEX period_sheet ON period (sheet_id, from_date);
