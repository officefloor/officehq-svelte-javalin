-- A sheet's holidays: a claim's due-by fixed at creation is moved past any holiday on the sheet
-- then, to the next day that is not a holiday. A date is on a sheet's list at most once.
CREATE TABLE sheet_holiday (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT sheet_holiday_day UNIQUE (sheet_id, holiday_date)
);
