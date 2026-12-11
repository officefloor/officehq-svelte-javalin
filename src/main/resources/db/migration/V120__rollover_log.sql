-- Each year-end rollover made on a sheet: the old fiscal year, who made it and the sheet's today
-- then. The last one on a sheet may be undone (undone set) by the steward who made it, on the same
-- sheet-today: the periods it made (rollover_period) are removed and the opening balances it set
-- (rollover_opening) are taken back.
CREATE TABLE rollover (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       INT          NOT NULL,
    made_by  VARCHAR(200) NOT NULL,
    made_on  DATE         NOT NULL,
    undone   BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX rollover_sheet ON rollover (sheet_id, id);
CREATE TABLE rollover_period (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id   BIGINT NOT NULL
);
CREATE TABLE rollover_opening (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    opening_id  BIGINT NOT NULL
);
