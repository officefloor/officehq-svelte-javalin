-- Each rollover of a sheet: the fiscal year it rolled over, who made it and on which sheet-today,
-- and whether it has been undone. Its maker can undo the sheet's last rollover on the same
-- sheet-today: the periods it generated (rollover_period) are removed and the opening balances it
-- set (rollover_opening) are taken back.
CREATE TABLE rollover (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       INT          NOT NULL,
    made_by  VARCHAR(200) NOT NULL,
    made_on  DATE         NOT NULL,
    undone   BOOLEAN      DEFAULT FALSE NOT NULL
);
CREATE INDEX rollover_sheet ON rollover (sheet_id);

-- A period a rollover generated (no reference: undoing removes the period).
CREATE TABLE rollover_period (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id   BIGINT NOT NULL
);

-- An opening balance a rollover set (no reference: undoing removes the opening balance).
CREATE TABLE rollover_opening (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    opening_id  BIGINT NOT NULL
);
