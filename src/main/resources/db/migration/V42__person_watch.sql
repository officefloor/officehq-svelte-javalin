-- Who watches a person: one row per watching user, in the order they started watching (id).
-- Unwatching deletes the row; watching again adds a new one at the end of the order.
CREATE TABLE person_watch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    user_name VARCHAR(200) NOT NULL,
    CONSTRAINT person_watch_unique UNIQUE (sheet_id, person_id, user_name)
);
