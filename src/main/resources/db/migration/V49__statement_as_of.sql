-- A statement may be taken as of a date on or before the sheet's today: it sees every change made
-- while the sheet's today was on or before that date, and none made later. So the changes that
-- feed a claim's figures are kept with the sheet's today they were made on (made_on), and, for a
-- value later replaced, the sheet's today it was replaced on (gone_on; null: still in force). A row
-- stood as of a date when made_on <= it and gone_on is null or after it. The live tables keep
-- serving the screen; these histories are only read for a statement taken as of a date.

-- The sheet's today when the person was added; a statement as of an earlier date is refused.
ALTER TABLE person ADD COLUMN added_on DATE;

-- Every rate set, as grade_rate held it.
CREATE TABLE rate_history (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)    NOT NULL,
    rate      DECIMAL(7, 2) NOT NULL,
    from_date DATE,
    to_date   DATE,
    made_on   DATE          NOT NULL,
    gone_on   DATE
);
CREATE INDEX rate_history_sheet ON rate_history (sheet_id, grade);

-- Every dated setting value recorded, as setting_value held it.
CREATE TABLE setting_history (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    made_on     DATE         NOT NULL,
    gone_on     DATE
);
CREATE INDEX setting_history_sheet ON setting_history (sheet_id, setting_key);

-- Every grade recorded for a person, as person_grade held it.
CREATE TABLE grade_history (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    grade     VARCHAR(1)   NOT NULL,
    from_date DATE,
    made_on   DATE         NOT NULL,
    gone_on   DATE
);
CREATE INDEX grade_history_sheet ON grade_history (sheet_id, person_id);

-- The sheet's today a hold was made on (null: before this was kept, counted from the start).
ALTER TABLE person_hold ADD COLUMN made_on DATE;

-- Every retirement date set for a person, in order; the last made on or before a date stood then.
CREATE TABLE retire_history (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id    BIGINT       NOT NULL REFERENCES person (id),
    retired_from DATE         NOT NULL,
    made_on      DATE         NOT NULL
);
CREATE INDEX retire_history_sheet ON retire_history (sheet_id, person_id);

-- Every change to a claim's statement binding (stated, stated_due), in order; the last made on or
-- before a date stood then (none: unbound).
CREATE TABLE claim_bind (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id   BIGINT         NOT NULL REFERENCES claim (id),
    stated     BOOLEAN        NOT NULL,
    stated_due DECIMAL(14, 2),
    made_on    DATE           NOT NULL
);
CREATE INDEX claim_bind_sheet ON claim_bind (sheet_id, claim_id, id);

-- The sheet's today a claim was deferred on (null: never deferred).
ALTER TABLE claim ADD COLUMN deferred_on DATE;
