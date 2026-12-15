-- Each year end rollover, kept so the last one can be undone on the sheet-today it was made: who made it,
-- the sheet's today then, the fiscal year it rolled over, and whether it has been undone.
CREATE TABLE rollover (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    made_by   VARCHAR(200) NOT NULL,
    made_on   DATE         NOT NULL,
    fy        INT          NOT NULL,
    undone    BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX rollover_sheet ON rollover (sheet_id, id);
-- The periods a rollover generated and the opening balances it set: what an undo takes back.
CREATE TABLE rollover_period (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id   BIGINT NOT NULL,
    PRIMARY KEY (rollover_id, period_id)
);
CREATE TABLE rollover_opening (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    opening_id  BIGINT NOT NULL,
    PRIMARY KEY (rollover_id, opening_id)
);
