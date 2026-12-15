-- A merge of one person into another, kept so the steward who made it can undo it on the same
-- sheet-today: the merged person's own row (its id and fields), grades and terms, the claims and
-- aliases that moved with them, and the alias their name became. Only the last merge into a person
-- can be undone, once.
CREATE TABLE person_merge (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id      VARCHAR(200) NOT NULL,
    into_id       BIGINT       NOT NULL,
    from_id       BIGINT       NOT NULL,
    merged_on     DATE         NOT NULL,
    merged_by     VARCHAR(200) NOT NULL,
    undone        BOOLEAN      NOT NULL DEFAULT FALSE,
    name          VARCHAR(500) NOT NULL,
    version       INT          NOT NULL,
    retired_from  DATE,
    terms         INT,
    contact       VARCHAR(500),
    origin_sheet  VARCHAR(200),
    tags          VARCHAR(2000),
    origin_on     DATE,
    flag_reason   VARCHAR(500),
    flag_until    DATE,
    approver      VARCHAR(200),
    name_alias_id BIGINT
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);
CREATE TABLE person_merge_grade (
    merge_id  BIGINT      NOT NULL REFERENCES person_merge (id),
    from_date DATE,
    grade     VARCHAR(50) NOT NULL
);
CREATE TABLE person_merge_terms (
    merge_id  BIGINT NOT NULL REFERENCES person_merge (id),
    from_date DATE   NOT NULL,
    terms     INT
);
CREATE TABLE person_merge_claim (
    merge_id   BIGINT NOT NULL REFERENCES person_merge (id),
    claim_id   BIGINT NOT NULL,
    list_order BIGINT
);
CREATE TABLE person_merge_alias (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    alias_id BIGINT NOT NULL
);
