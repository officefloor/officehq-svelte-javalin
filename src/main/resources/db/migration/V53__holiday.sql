-- The holidays of a sheet: a date at most once per sheet. A claim's due-by, fixed when it is
-- created, is moved past the holidays on the sheet at that moment.
CREATE TABLE holiday (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL,
    holiday_date DATE NOT NULL,
    UNIQUE (sheet_id, holiday_date)
);
