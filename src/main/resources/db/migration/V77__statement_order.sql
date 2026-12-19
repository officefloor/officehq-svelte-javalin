-- A statement's place among its person's statements: the last is the one with the highest seq, then
-- the highest id. A statement taken has seq 0; statements that come with a merged (or transferred and
-- merged) person into one who already has statements are placed before that person's own, so the
-- receiving person's last statement stays theirs.
ALTER TABLE statement ADD COLUMN seq BIGINT DEFAULT 0 NOT NULL;
