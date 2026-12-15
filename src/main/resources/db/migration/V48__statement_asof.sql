-- A statement can be taken as of a date on or before the sheet's today (asof; null: taken now, on taken_on).
-- To work out the figures as they stood at the end of a past date, every change that moves a figure is
-- also logged with the sheet's today when it was made (made_on): a change counts as of a date when it was
-- made while the sheet's today was on or before that date. Rows from before this change count always.
ALTER TABLE statement ADD COLUMN asof DATE;

-- When a person was added: before it, they are not on the sheet.
ALTER TABLE person ADD COLUMN added_on DATE NOT NULL DEFAULT DATE '0001-01-01';

-- Each rate set: as of a date, a grade's rate from a from-date is the latest one set by then.
CREATE TABLE rate_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)    NOT NULL,
    pct       DECIMAL(7, 2) NOT NULL,
    from_date DATE,
    to_date   DATE,
    made_on   DATE          NOT NULL
);
CREATE INDEX rate_log_sheet ON rate_log (sheet_id, id);
INSERT INTO rate_log (sheet_id, grade, pct, from_date, to_date, made_on)
SELECT sheet_id, grade, pct, from_date, to_date, DATE '0001-01-01' FROM rate;

-- Each dated setting saved.
CREATE TABLE setting_log (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40)  NOT NULL,
    made_on     DATE         NOT NULL
);
CREATE INDEX setting_log_sheet ON setting_log (sheet_id, id);
INSERT INTO setting_log (sheet_id, setting_key, from_date, setting, made_on)
SELECT sheet_id, setting_key, from_date, setting, DATE '0001-01-01' FROM setting_value;

-- Each dated grade recorded for a person.
CREATE TABLE grade_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT     NOT NULL REFERENCES person (id),
    from_date DATE       NOT NULL,
    grade     VARCHAR(1) NOT NULL,
    made_on   DATE       NOT NULL
);
CREATE INDEX grade_log_person ON grade_log (person_id, id);
INSERT INTO grade_log (person_id, from_date, grade, made_on)
SELECT person_id, from_date, grade, DATE '0001-01-01' FROM person_grade;

-- When a hold, and a retirement, was recorded.
ALTER TABLE person_hold ADD COLUMN made_on DATE NOT NULL DEFAULT DATE '0001-01-01';
ALTER TABLE person ADD COLUMN retired_on DATE;
UPDATE person SET retired_on = DATE '0001-01-01' WHERE retired_from IS NOT NULL;

-- Each version of a claim's person, amount, date, due-by and deferral, and of its statement binding,
-- written whenever one of them changes.
CREATE TABLE claim_version (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id       BIGINT         NOT NULL REFERENCES claim (id),
    person_id      BIGINT         NOT NULL,
    amount         DECIMAL(14, 2) NOT NULL,
    claim_date     DATE           NOT NULL,
    due_by         DATE           NOT NULL,
    deferred_until DATE,
    stated         BOOLEAN        NOT NULL,
    stated_due     DECIMAL(14, 2),
    made_on        DATE           NOT NULL
);
CREATE INDEX claim_version_claim ON claim_version (claim_id, id);
INSERT INTO claim_version (claim_id, person_id, amount, claim_date, due_by, deferred_until, stated, stated_due, made_on)
SELECT id, person_id, amount, claim_date, due_by, deferred_until, stated, stated_due, DATE '0001-01-01' FROM claim;
