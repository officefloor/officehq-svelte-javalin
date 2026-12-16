-- Each rollover made on a sheet: who made it, the fiscal year rolled over and the sheet's today it
-- was made on. The periods it generated and the opening balances it set carry its id, so the last
-- rollover can be undone (by its maker, on the same sheet-today) by removing them.
CREATE TABLE rollover (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       VARCHAR(20)  NOT NULL,
    made_by  VARCHAR(200) NOT NULL,
    made_on  DATE         NOT NULL,
    undone   BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX rollover_sheet ON rollover (sheet_id, id);
ALTER TABLE period ADD COLUMN rollover_id BIGINT;
ALTER TABLE person_opening ADD COLUMN rollover_id BIGINT;
