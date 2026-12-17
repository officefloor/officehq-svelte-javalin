-- Each rollover made on a sheet, so the last one can be undone: the fiscal year rolled over, who made
-- it and the sheet's today it was made on. The periods it generated are listed in rollover_period,
-- and the opening rows it set carry its id. An undone rollover is kept, marked undone.
CREATE TABLE rollover (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       INT          NOT NULL,
    by_user  VARCHAR(255) NOT NULL,
    made_on  DATE         NOT NULL,
    undone   BOOLEAN      DEFAULT FALSE NOT NULL
);

CREATE TABLE rollover_period (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id   BIGINT NOT NULL,
    PRIMARY KEY (rollover_id, period_id)
);

ALTER TABLE period_opening ADD COLUMN rollover_id BIGINT;
