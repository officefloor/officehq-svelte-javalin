-- A pool's members may also be other pools of the sheet, each with a share percent like a person's.
-- A pool is a member of at most one pool. Positions are shared with pool_member: a pool's members
-- (people and pools) are listed together in the order added.
CREATE TABLE pool_pool (
    sheet_id    VARCHAR(200)  NOT NULL,
    pool_name   VARCHAR(600)  NOT NULL,
    member_pool VARCHAR(600)  NOT NULL,
    share       DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100),
    position    BIGINT        NOT NULL,
    PRIMARY KEY (sheet_id, member_pool),
    FOREIGN KEY (sheet_id, pool_name) REFERENCES pool (sheet_id, name),
    FOREIGN KEY (sheet_id, member_pool) REFERENCES pool (sheet_id, name)
);
