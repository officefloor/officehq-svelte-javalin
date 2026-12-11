-- The sheet's holidays: a date at most once per sheet. A claim's due-by, fixed when the claim is
-- created, is moved past the holidays on the sheet then (to the next day that is not a holiday).
CREATE TABLE holiday (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    holiday_date DATE         NOT NULL,
    CONSTRAINT holiday_once UNIQUE (sheet_id, holiday_date)
);

CREATE TRIGGER holiday_history AFTER INSERT, UPDATE, DELETE ON holiday FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
