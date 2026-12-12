-- Each merge of one person into another on the sheet, so the last merge into a person can be undone
-- on the same sheet-today by whoever made it: the merged person as they stood (same id), their dated
-- grades and terms, the claims and aliases that moved with them, and the alias their name became.
CREATE TABLE person_merge (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    into_id      BIGINT       NOT NULL,
    from_id      BIGINT       NOT NULL,
    merged_on    DATE         NOT NULL,
    merged_by    VARCHAR(100) NOT NULL,
    undone       BOOLEAN      DEFAULT FALSE NOT NULL,
    name         VARCHAR(200) NOT NULL,
    grade        CHAR(1)      NOT NULL,
    terms        INT,
    approver     VARCHAR(100),
    contact      VARCHAR(320),
    origin       VARCHAR(200),
    tags         VARCHAR(1000),
    arrived_on   DATE,
    flag_reason  VARCHAR(500),
    flag_until   DATE,
    name_alias_id BIGINT
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);

-- What moved with a merge: claim ids, alias ids, and the merged person's dated grades and terms.
CREATE TABLE person_merge_claim (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    claim_id BIGINT NOT NULL,
    PRIMARY KEY (merge_id, claim_id)
);
CREATE TABLE person_merge_alias (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    alias_id BIGINT NOT NULL,
    PRIMARY KEY (merge_id, alias_id)
);
CREATE TABLE person_merge_grade (
    merge_id  BIGINT  NOT NULL REFERENCES person_merge (id),
    from_date DATE    NOT NULL,
    grade     CHAR(1) NOT NULL,
    PRIMARY KEY (merge_id, from_date)
);
CREATE TABLE person_merge_terms (
    merge_id  BIGINT NOT NULL REFERENCES person_merge (id),
    from_date DATE   NOT NULL,
    terms     INT,
    PRIMARY KEY (merge_id, from_date)
);
