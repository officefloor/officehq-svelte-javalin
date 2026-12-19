-- Each pool member's cut for a closed or soft-closed period, fixed when the period was closed (or
-- soft-closed): the cut as it stood at that moment, by pool id (a crew's pool is -crewId) and member
-- key (the person's id, or pool:<id> for a member pool); cut NULL when the member had none. A member
-- with no line (added after the close) has none for the period. Reopening deletes the period's lines.
CREATE TABLE period_pool_cut (
    period_id BIGINT NOT NULL REFERENCES period (id),
    pool_id BIGINT NOT NULL,
    member_key VARCHAR(64) NOT NULL,
    cut DECIMAL(19, 2),
    PRIMARY KEY (period_id, pool_id, member_key)
);
