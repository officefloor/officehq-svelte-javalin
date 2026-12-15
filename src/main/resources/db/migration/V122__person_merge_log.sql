-- Each merge of one person into another on a sheet is logged, so the last merge into a person can be
-- undone by the steward who made it on the same sheet-today: the merged person's own row (as it was when
-- merged), the claims that came from them (with where they were listed), their own aliases, the alias their
-- name became, and their dated grades and terms. A merge undone, or one that can no longer be undone (a
-- transfer merged someone into the person since), is marked undone.
CREATE TABLE person_merge (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL,
    into_id      BIGINT       NOT NULL,
    from_id      BIGINT       NOT NULL,
    merged_by    VARCHAR(200) NOT NULL,
    merged_on    DATE         NOT NULL,
    undone       BOOLEAN      NOT NULL DEFAULT FALSE,
    name_alias   BIGINT,
    name         VARCHAR(500) NOT NULL,
    grade        VARCHAR(1)   NOT NULL,
    terms        INT,
    origin_sheet VARCHAR(255),
    approver     VARCHAR(200),
    added_on     DATE         NOT NULL,
    tags         VARCHAR(1000),
    contact      VARCHAR(500),
    arrived_on   DATE,
    flag_reason  VARCHAR(500),
    flag_until   DATE,
    version      INT          NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);

CREATE TABLE person_merge_claim (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    claim_id BIGINT NOT NULL,
    listed   BIGINT
);
CREATE INDEX person_merge_claim_merge ON person_merge_claim (merge_id);

CREATE TABLE person_merge_alias (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    alias_id BIGINT NOT NULL
);
CREATE INDEX person_merge_alias_merge ON person_merge_alias (merge_id);

CREATE TABLE person_merge_grade (
    merge_id  BIGINT     NOT NULL REFERENCES person_merge (id),
    from_date DATE       NOT NULL,
    grade     VARCHAR(1) NOT NULL
);
CREATE INDEX person_merge_grade_merge ON person_merge_grade (merge_id);

CREATE TABLE person_merge_grade_log (
    merge_id  BIGINT     NOT NULL REFERENCES person_merge (id),
    log_id    BIGINT     NOT NULL,
    from_date DATE       NOT NULL,
    grade     VARCHAR(1) NOT NULL,
    made_on   DATE       NOT NULL
);
CREATE INDEX person_merge_grade_log_merge ON person_merge_grade_log (merge_id);

CREATE TABLE person_merge_terms (
    merge_id  BIGINT NOT NULL REFERENCES person_merge (id),
    from_date DATE   NOT NULL,
    days      INT
);
CREATE INDEX person_merge_terms_merge ON person_merge_terms (merge_id);
