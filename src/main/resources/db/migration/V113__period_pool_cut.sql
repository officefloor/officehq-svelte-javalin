-- Closing or soft-closing a period fixes every pool member's cut for it as it stood at that moment:
-- one row per member with a cut of a pool that showed cuts then. pool_id is the pool's id, or the
-- crew's id negated for the pool a crew is; member_key is the person's id, or pool-<name> for a
-- member pool. A pool (or member) with no row shows no fixed cut. Reopening deletes the rows.
CREATE TABLE period_pool_cut (
    period_id  BIGINT         NOT NULL REFERENCES period (id),
    pool_id    BIGINT         NOT NULL,
    member_key VARCHAR(300)   NOT NULL,
    cut        DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, pool_id, member_key)
);
