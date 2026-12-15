-- An OPEN or PENDING claim can be held (and released). While held it leaves every live total as a held
-- person's claims do: a figure a statement binds stays in. The flag stays as it was once the claim moves on.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
