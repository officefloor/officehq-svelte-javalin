-- A sheet's pools: a name (trimmed, not blank, each on the sheet once), in the order added.
CREATE TABLE pool (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200) NOT NULL,
    UNIQUE (sheet_id, name)
);
-- A pool's members: people of the same sheet, each in a pool at most once, with a share percent
-- (more than 0.00, at most 100.00). A person can be in several pools.
CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    pool_id   BIGINT       NOT NULL REFERENCES pool (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (pool_id, person_id),
    CHECK (share > 0 AND share <= 100)
);
