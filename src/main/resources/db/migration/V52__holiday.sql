-- The sheet's holidays: a claim's due-by, fixed when it is created, that falls on one of these
-- is moved to the next day that is not a holiday. Adding a holiday leaves existing due-bys alone.
CREATE TABLE holiday (
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    PRIMARY KEY (sheet_id, holiday_date)
);
