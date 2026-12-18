-- A cloned sheet records the sheet it was cloned from, not dated: a grade with no rate in force on a
-- date on the clone nor on its parents takes the source's (then the source's parents', then its
-- source's, and so on). Like the parent, it carries no as-of trigger.
CREATE TABLE sheet_source (
    sheet_id  VARCHAR(200) PRIMARY KEY REFERENCES sheet (id),
    source_id VARCHAR(200) NOT NULL REFERENCES sheet (id)
);
