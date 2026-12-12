-- Each rollover made on a sheet: who made it, the sheet's today it was made on and the fiscal year it
-- rolled over. The periods it generated and the opening balances it set carry its id, so the last
-- rollover can be undone (on the same sheet-today, by the same user): those are removed and the
-- rollover is marked undone.
CREATE TABLE rollover (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy        INT          NOT NULL,
    made_by   VARCHAR(200) NOT NULL,
    made_on   DATE         NOT NULL,
    undone    BOOLEAN      DEFAULT FALSE NOT NULL
);
CREATE INDEX rollover_sheet ON rollover (sheet_id, id);
ALTER TABLE period ADD COLUMN rollover_id BIGINT NULL;
ALTER TABLE period_opening ADD COLUMN rollover_id BIGINT NULL;
