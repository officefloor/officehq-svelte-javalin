-- Each pool member's cut for a closed or soft-closed period, fixed at the moment it was closed: the pool's
-- name, the member's key (the person's id, or pool:<name> for a member pool) and the cut (two decimals).
-- A member with no row had no cut then. Reopening removes the period's rows; a close takes them afresh.
CREATE TABLE period_pool_cut (
    period_id  BIGINT         NOT NULL REFERENCES period (id),
    pool       VARCHAR(500)   NOT NULL,
    member_key VARCHAR(520)   NOT NULL,
    cut        DECIMAL(14, 2) NOT NULL,
    seq        INT            NOT NULL,
    PRIMARY KEY (period_id, pool, member_key)
);
