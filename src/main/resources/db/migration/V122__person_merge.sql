-- Every merge of a person into another, so the last into a person can be undone: who was merged
-- (from_id, as they were when merged) into whom (into_id), by whom and on the sheet's today it was
-- made; the claims that moved (ids, comma-separated), the merged person's own aliases, and the
-- merged person's rows the merge dropped (person, grades, terms, holds, watchers, retirements and
-- snapshots), kept as JSON so they can be put back; undone once it has been undone.
CREATE TABLE person_merge (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    from_id   BIGINT       NOT NULL,
    into_id   BIGINT       NOT NULL,
    made_by   VARCHAR(200) NOT NULL,
    made_on   DATE         NOT NULL,
    claim_ids CLOB         NOT NULL,
    aliases   CLOB         NOT NULL,
    kept_rows CLOB         NOT NULL,
    undone    BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id);
