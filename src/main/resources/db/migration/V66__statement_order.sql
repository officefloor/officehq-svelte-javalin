-- The order a person's statements are listed in, the last one being the latest: a statement's own
-- id, unless it came with a merge (or a transfer merged on arrival). The merged person's statements
-- are then placed before the receiving person's own, keeping their order, so the receiving person's
-- last statement stays theirs (or, having none, becomes the merged person's).
ALTER TABLE statement ADD COLUMN list_order BIGINT;
