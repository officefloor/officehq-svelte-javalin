-- A person's version: raised by one on every saved edit, so an editor that loaded an older
-- version can be refused (someone else saved the person in the meantime).
ALTER TABLE person ADD COLUMN version INT NOT NULL DEFAULT 1;
