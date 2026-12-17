-- Periods on a sheet: a name (unique on the sheet, compared without regard to case) and a from and
-- to date, both inclusive. No two periods on a sheet overlap (enforced by the server, which adds a
-- period with the sheet locked). A claim belongs to the period whose dates contain its date, if any.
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
