-- Each pool member's cut for a period, fixed when the period was closed or soft-closed (the cuts as
-- they stood at that moment, worked out as the pools show them live). member_key is the member's key
-- within its pool: the person id, or pool-<name> for a pool. A pool showing no cuts then has no rows.
-- Closing afresh replaces the period's rows; reopening drops them.
CREATE TABLE period_pool_cut (
    period_id  BIGINT         NOT NULL REFERENCES period (id),
    pool_name  VARCHAR(600)   NOT NULL,
    member_key VARCHAR(700)   NOT NULL,
    cut        DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, pool_name, member_key)
);
