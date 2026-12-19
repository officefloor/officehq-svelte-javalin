-- Each merge of one person into another, kept so the steward who made it can undo the last merge into
-- a person on the same sheet-today: who made it, on which sheet-today, and whether it was undone.
CREATE TABLE person_merge (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    from_id BIGINT NOT NULL,
    into_id BIGINT NOT NULL,
    made_by VARCHAR(200) NOT NULL,
    made_on DATE NOT NULL,
    name_alias_id BIGINT,
    undone BOOLEAN DEFAULT FALSE NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);
-- The stored rows the merge removed (the merged person's own row, grades and terms), column by column,
-- so an undo can put them back as they were.
CREATE TABLE person_merge_row (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    table_name VARCHAR(100) NOT NULL,
    row_no INT NOT NULL,
    column_name VARCHAR(100) NOT NULL,
    column_value CLOB
);
CREATE INDEX person_merge_row_merge ON person_merge_row (merge_id, table_name, row_no);
-- The claims the merge moved (with their place in the merged person's list) and the aliases it moved.
CREATE TABLE person_merge_claim (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    claim_id BIGINT NOT NULL,
    list_order BIGINT NOT NULL
);
CREATE TABLE person_merge_alias (
    merge_id BIGINT NOT NULL REFERENCES person_merge (id),
    alias_id BIGINT NOT NULL
);
