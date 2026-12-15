-- A claim's place in its person's list: claims are listed newest first by `listed`, which a new
-- claim takes from a sequence when it is added and a reassigned claim takes again when it moves,
-- so the moved claim is its new person's newest whatever its date.
CREATE SEQUENCE claim_listed_seq START WITH 1;
ALTER TABLE claim ADD COLUMN listed BIGINT;
UPDATE claim SET listed = NEXT VALUE FOR claim_listed_seq;
ALTER TABLE claim ALTER COLUMN listed SET DEFAULT NEXT VALUE FOR claim_listed_seq;
ALTER TABLE claim ALTER COLUMN listed SET NOT NULL;
