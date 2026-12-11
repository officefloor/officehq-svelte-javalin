-- Who watches whom: a signed-in user watching a person on a sheet, at most once at a time. Rows are
-- kept in the order the watching started (id); stopping deletes the row, so watching again later
-- comes after everyone already watching.
CREATE TABLE person_watch (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    user_name VARCHAR(200) NOT NULL,
    CONSTRAINT person_watch_once UNIQUE (person_id, user_name)
);
CREATE INDEX person_watch_sheet ON person_watch (sheet_id, user_name);
CREATE INDEX person_watch_person ON person_watch (person_id, id);
