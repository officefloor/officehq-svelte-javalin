-- The sheet's holidays: a claim's due-by, fixed when it is created, is moved past any holiday on
-- the list then (to the next day that is not one). A date is on a sheet's list at most once.
CREATE TABLE holiday (
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    PRIMARY KEY (sheet_id, holiday_date)
);
