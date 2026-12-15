-- A user may watch a person on a sheet, at most once at a time. The id orders watchers by when they
-- started watching; unwatching deletes the row, so watching again starts afresh.
CREATE TABLE person_watch (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    user_name VARCHAR(200) NOT NULL,
    UNIQUE (person_id, user_name)
);
