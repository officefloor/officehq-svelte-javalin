-- Whether the person is on hold. While held, their OPEN claims count in no live total (their own
-- claimed and due-total, the sheet's totals, a period's due-total); their SETTLED claims still count.
ALTER TABLE person ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
