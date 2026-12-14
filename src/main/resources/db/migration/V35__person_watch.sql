-- The users watching a person, each at most once; id orders them by when they started watching
-- (stopping deletes the row, so watching again puts the user last).
CREATE TABLE person_watch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    user_name VARCHAR(200) NOT NULL,
    UNIQUE (person_id, user_name)
);
