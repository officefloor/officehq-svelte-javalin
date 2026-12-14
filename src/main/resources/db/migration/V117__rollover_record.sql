-- Each rollover made on a sheet: the old fiscal year, who made it and on which sheet-today, and
-- whether it has been undone. The periods it generated and the opening balances it set are kept
-- so the last rollover can be undone on the same sheet-today by the steward who made it.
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
