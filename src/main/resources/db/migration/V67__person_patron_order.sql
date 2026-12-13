-- The order in which a person named their patrons: a patron's share depends on it (the first-named
-- takes the remainder). Existing links keep their patron-id order.
ALTER TABLE person_patron ADD COLUMN seq BIGINT AUTO_INCREMENT;
