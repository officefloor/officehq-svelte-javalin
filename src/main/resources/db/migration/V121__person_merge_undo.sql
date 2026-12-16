-- A merge of one person into another, kept so the steward who made it can undo it on the same
-- sheet's today: who made it and when, the merged person's id and name, the person merged into.
-- The last such row for a person merged into is the merge an undo takes back; an undo removes it.
CREATE TABLE person_merge (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    from_id   BIGINT       NOT NULL,
    from_name VARCHAR(500) NOT NULL,
    into_id   BIGINT       NOT NULL,
    by_user   VARCHAR(200) NOT NULL,
    made_on   DATE         NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);
-- The claims the merge moved to the person merged into.
CREATE TABLE person_merge_claim (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id) ON DELETE CASCADE,
    claim_id BIGINT NOT NULL
);
-- The names the merge made aliases of the person merged into: the merged person's name
-- (own = FALSE) and their own aliases (own = TRUE, which go back to them on an undo).
CREATE TABLE person_merge_alias (
    merge_id BIGINT       NOT NULL REFERENCES person_merge (id) ON DELETE CASCADE,
    seq      INT          NOT NULL,
    alias    VARCHAR(500) NOT NULL,
    own      BOOLEAN      NOT NULL
);
-- The stored rows the merge dropped (the person and their own records: grades, terms, statements,
-- holds, retirements, snapshots, watchers), column by column, so an undo can put them back.
CREATE TABLE person_merge_value (
    merge_id  BIGINT        NOT NULL REFERENCES person_merge (id) ON DELETE CASCADE,
    tbl       VARCHAR(100)  NOT NULL,
    row_no    INT           NOT NULL,
    col       VARCHAR(100)  NOT NULL,
    val       VARCHAR(1000000)
);
CREATE INDEX person_merge_value_merge ON person_merge_value (merge_id, tbl, row_no);
