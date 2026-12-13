-- The sheet's pools: a name (trimmed, at most once per sheet) and members. A member is a person of
-- the sheet with a share percent (more than 0.00, at most 100.00); a person is at most once in a
-- pool but may be in several pools.
CREATE TABLE pool (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    name     VARCHAR(200) NOT NULL,
    UNIQUE (sheet_id, name)
);

CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    pool_id   BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (pool_id, person_id)
);
