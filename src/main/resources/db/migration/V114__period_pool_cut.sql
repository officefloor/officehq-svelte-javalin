-- Each pool member's cut fixed when a period is closed or soft-closed, as it stood at that moment
-- (the pools, crews, pot and holds then); dropped when the period is reopened, its cuts live again.
-- member_key is the member's key in its pool: the person's id, or pool-<name> for a pool.
CREATE TABLE period_pool_cut (
    period_id  BIGINT         NOT NULL REFERENCES period (id) ON DELETE CASCADE,
    pool_name  VARCHAR(200)   NOT NULL,
    member_key VARCHAR(220)   NOT NULL,
    cut        DECIMAL(14, 2) NOT NULL,
    PRIMARY KEY (period_id, pool_name, member_key)
);
