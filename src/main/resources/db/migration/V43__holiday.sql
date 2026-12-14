-- The sheet's holidays: dates a due-by fixed at a claim's creation is moved past (to the next day
-- that is not a holiday). Each date is on a sheet's list once.
CREATE TABLE holiday (
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    PRIMARY KEY (sheet_id, holiday_date)
);
