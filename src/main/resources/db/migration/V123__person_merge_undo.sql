-- Each merge of a person into another: who made it and the sheet's today it was made on, with the
-- claims and aliases that came from the merged person and the alias their name became, so the last
-- merge into a person can be undone (on the same sheet-today, by the same user).
CREATE TABLE person_merge (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id       VARCHAR(200) NOT NULL REFERENCES sheet (id),
    from_id        BIGINT       NOT NULL,
    into_id        BIGINT       NOT NULL,
    name_alias_id  BIGINT       NULL,
    made_by        VARCHAR(200) NOT NULL,
    made_on        DATE         NOT NULL,
    undone         BOOLEAN      DEFAULT FALSE NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (into_id, id);
CREATE TABLE person_merge_claim (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    claim_id BIGINT NOT NULL
);
CREATE INDEX person_merge_claim_merge ON person_merge_claim (merge_id);
CREATE TABLE person_merge_alias (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    alias_id BIGINT NOT NULL
);
CREATE INDEX person_merge_alias_merge ON person_merge_alias (merge_id);
