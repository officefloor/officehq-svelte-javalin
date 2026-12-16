-- Cut history: each pool, pool membership, crew and crew membership records the sheet's today on
-- which it was added (rows from before this change hold from the start of time), and every save of
-- the pot is kept with the sheet's today it was saved on (NULL value: blank, none). The pot as it
-- stood at the end of a day is the latest saved on or before it (none before the first). A
-- period's cuts are worked out from these as at the period's to-date.
ALTER TABLE pool ADD COLUMN added_on DATE DEFAULT DATE '0001-01-01' NOT NULL;
ALTER TABLE pool_member ADD COLUMN added_on DATE DEFAULT DATE '0001-01-01' NOT NULL;
ALTER TABLE crew ADD COLUMN added_on DATE DEFAULT DATE '0001-01-01' NOT NULL;
ALTER TABLE crew_member ADD COLUMN added_on DATE DEFAULT DATE '0001-01-01' NOT NULL;

CREATE TABLE pot_value (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    set_on   DATE         NOT NULL,
    pot      DECIMAL(14, 2)
);
INSERT INTO pot_value (sheet_id, set_on, pot) SELECT id, DATE '0001-01-01', pot FROM sheet WHERE pot IS NOT NULL;
