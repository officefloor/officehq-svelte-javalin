-- The sheet's pools: a name (trimmed, not blank, one pool per name on a sheet); seq keeps the
-- order they were added.
CREATE TABLE pool (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(500) NOT NULL,
    seq      BIGINT       AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
-- A pool's members: a person at most once per pool, with a share percent (more than 0.00, at most
-- 100.00). A person can be in several pools. seq keeps the order they were added.
CREATE TABLE pool_member (
    sheet_id  VARCHAR(200)  NOT NULL,
    pool_name VARCHAR(500)  NOT NULL,
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    seq       BIGINT        AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, pool_name, person_id),
    FOREIGN KEY (sheet_id, pool_name) REFERENCES pool (sheet_id, name)
);
