-- History kept so a statement can be taken as of an earlier date: every change that moves a figure is
-- recorded with made_on, the sheet's today when it was made. The state as of a date is, for each thing,
-- its latest record (by id) made on or before that date. Rows that predate this history count as made
-- at the beginning of time.

-- The sheet's today when the person was added; NULL (before this history) counts as always there.
ALTER TABLE person ADD COLUMN added_on DATE;

-- A hold counts from the day it was made.
ALTER TABLE person_hold ADD COLUMN made_on DATE DEFAULT DATE '0001-01-01' NOT NULL;

-- Each retirement date a person was given (retired_from NULL: not retired).
CREATE TABLE person_retire_history (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id    BIGINT NOT NULL REFERENCES person (id),
    retired_from DATE,
    made_on      DATE   NOT NULL
);
CREATE INDEX person_retire_history_person ON person_retire_history (person_id, id);
INSERT INTO person_retire_history (person_id, retired_from, made_on)
    SELECT id, retired_from, DATE '0001-01-01' FROM person WHERE retired_from IS NOT NULL;

-- Each grade recorded for a person from a from-date (NULL: from the start).
CREATE TABLE person_grade_history (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT  NOT NULL REFERENCES person (id),
    from_date DATE,
    grade     CHAR(1) NOT NULL,
    made_on   DATE    NOT NULL
);
CREATE INDEX person_grade_history_person ON person_grade_history (person_id, id);
INSERT INTO person_grade_history (person_id, from_date, grade, made_on)
    SELECT person_id, from_date, grade, DATE '0001-01-01' FROM person_grade;

-- Each rate set for a grade and from-date (NULL: from the start).
CREATE TABLE rate_history (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL,
    grade     CHAR(1)       NOT NULL,
    from_date DATE,
    pct       DECIMAL(5, 2) NOT NULL,
    to_date   DATE,
    made_on   DATE          NOT NULL
);
CREATE INDEX rate_history_sheet ON rate_history (sheet_id, grade, id);
INSERT INTO rate_history (sheet_id, grade, from_date, pct, to_date, made_on)
    SELECT sheet_id, grade, from_date, pct, to_date, DATE '0001-01-01' FROM rate;

-- Each value a dated setting was given from a from-date, and each policy date set (setting_key
-- 'policy-date', from_date the beginning of time, setting the date as text or NULL for blank).
CREATE TABLE setting_history (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    made_on     DATE         NOT NULL
);
CREATE INDEX setting_history_sheet ON setting_history (sheet_id, setting_key, id);
INSERT INTO setting_history (sheet_id, setting_key, from_date, setting, made_on)
    SELECT sheet_id, setting_key, from_date, setting, DATE '0001-01-01' FROM setting_value;
INSERT INTO setting_history (sheet_id, setting_key, from_date, setting, made_on)
    SELECT id, 'policy-date', DATE '0001-01-01', CAST(policy_date AS VARCHAR), DATE '0001-01-01' FROM sheet
    WHERE policy_date IS NOT NULL;

-- A claim as it stood after each change to it: whose it was, its figures, its status and its binding.
CREATE TABLE claim_history (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id       BIGINT         NOT NULL REFERENCES claim (id),
    sheet_id       VARCHAR(200)   NOT NULL,
    person_id      BIGINT         NOT NULL,
    amount         DECIMAL(14, 2) NOT NULL,
    claim_date     DATE           NOT NULL,
    due_by         DATE           NOT NULL,
    status         VARCHAR(10)    NOT NULL,
    settled_due    DECIMAL(14, 2),
    stated         BOOLEAN        NOT NULL,
    stated_due     DECIMAL(14, 2),
    stated_na      BOOLEAN        NOT NULL,
    deferred_until DATE,
    made_on        DATE           NOT NULL
);
CREATE INDEX claim_history_sheet ON claim_history (sheet_id, claim_id, id);
INSERT INTO claim_history (claim_id, sheet_id, person_id, amount, claim_date, due_by, status, settled_due, stated,
        stated_due, stated_na, deferred_until, made_on)
    SELECT id, sheet_id, person_id, amount, claim_date, due_by, status, settled_due, stated, stated_due, stated_na,
        deferred_until, DATE '0001-01-01' FROM claim;
