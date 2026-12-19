-- Each rollover made on a sheet, so the last one can be undone on the sheet-today it was made: who
-- made it, on which sheet-today, for which old fiscal year, and whether it has been undone.
CREATE TABLE rollover (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy VARCHAR(20) NOT NULL,
    made_by VARCHAR(200) NOT NULL,
    made_on DATE NOT NULL,
    undone BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX rollover_sheet ON rollover (sheet_id, id);

-- The periods a rollover generated.
CREATE TABLE rollover_period (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id BIGINT NOT NULL,
    PRIMARY KEY (rollover_id, period_id)
);

-- The amounts a rollover added to opening balances.
CREATE TABLE rollover_opening (
    rollover_id BIGINT NOT NULL REFERENCES rollover (id),
    period_id BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (rollover_id, period_id, person_id)
);
