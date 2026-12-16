-- A sheet's pools: a pool's name is unique on its sheet. A pool's members are people of the sheet,
-- each with a share percent; a person is in a pool at most once, and may be in several pools.
CREATE TABLE pool (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(255) NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT pool_name UNIQUE (sheet_id, name)
);

CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    pool_id   BIGINT NOT NULL REFERENCES pool (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT pool_member_once UNIQUE (pool_id, person_id)
);
