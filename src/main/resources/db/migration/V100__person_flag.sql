-- A steward's flag on a person: a reason, in force while the sheet's today is on or before its
-- until-date. A person has at most one flag; flagging again replaces it.
CREATE TABLE person_flag (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    person_id  BIGINT        NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    reason     VARCHAR(1000) NOT NULL,
    until_date DATE          NOT NULL,
    UNIQUE (person_id)
);
CREATE INDEX person_flag_sheet ON person_flag (sheet_id);
