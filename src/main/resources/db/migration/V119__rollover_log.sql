-- Each rollover of a sheet, so its steward can undo the last one on the sheet-today it was made:
-- who made it, the fiscal year rolled over, the sheet's today then, the ids of the periods it
-- generated (comma-separated) and the opening figures it added (person:period:amount, separated by
-- semicolons). Undoing it marks it undone; only the sheet's latest rollover can be undone.
CREATE TABLE rollover_log (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    by_user    VARCHAR(200)  NOT NULL,
    fy         INT           NOT NULL,
    made_on    DATE          NOT NULL,
    period_ids VARCHAR(10000) NOT NULL DEFAULT '',
    openings   VARCHAR(100000) NOT NULL DEFAULT '',
    undone     BOOLEAN       DEFAULT FALSE NOT NULL
);
CREATE INDEX rollover_log_sheet ON rollover_log (sheet_id, id);
