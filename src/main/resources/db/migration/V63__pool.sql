-- The sheet's pools: a name (trimmed, not blank) is on a sheet at most once; added_seq keeps the order
-- they were added in.
CREATE TABLE pool (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(500) NOT NULL,
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
-- A pool's members: a person of the sheet is in a pool at most once, with a share percent
-- (more than 0.00, at most 100.00). A person can be in several pools.
CREATE TABLE pool_member (
    sheet_id  VARCHAR(200)  NOT NULL,
    pool      VARCHAR(500)  NOT NULL,
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100),
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, pool, person_id),
    FOREIGN KEY (sheet_id, pool) REFERENCES pool (sheet_id, name)
);
