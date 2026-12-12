-- A sheet's holidays: dates, each on the list once. A claim's due-by, fixed when the claim is
-- created, is moved past the holidays on the sheet then: to the next day that is not a holiday.
CREATE TABLE holiday (
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    PRIMARY KEY (sheet_id, holiday_date)
);
