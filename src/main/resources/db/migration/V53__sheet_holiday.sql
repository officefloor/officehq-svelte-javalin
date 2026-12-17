-- The sheet's holidays: a claim's due-by, fixed when it is created, is moved past any holiday on the
-- list then. A date is on a sheet's list at most once.
CREATE TABLE sheet_holiday (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    holiday DATE NOT NULL,
    CONSTRAINT sheet_holiday_unique UNIQUE (sheet_id, holiday)
);
