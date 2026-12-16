-- The users watching a person, each at most once; seq orders them by when they started watching.
CREATE TABLE person_watch (
    seq       BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    user_name VARCHAR(200) NOT NULL,
    CONSTRAINT person_watch_once UNIQUE (person_id, user_name)
);
