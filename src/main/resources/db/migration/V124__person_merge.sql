-- Each merge of a person into another on the sheet, so the last merge into a person can be undone
-- by its steward on the same sheet-today it was made (merged_on). The merged person's own row and the
-- rows that went with them are kept (snapshot, JSON), with the claims and aliases that moved to the
-- other (claim ids, alias ids, and the alias their name became). undone marks a merge undone.
CREATE TABLE person_merge (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id      VARCHAR(200) NOT NULL,
    person_id     BIGINT       NOT NULL,
    into_id       BIGINT       NOT NULL,
    merged_by     VARCHAR(200) NOT NULL,
    merged_on     DATE         NOT NULL,
    snapshot      CHARACTER LARGE OBJECT NOT NULL,
    undone        BOOLEAN      DEFAULT FALSE NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);
