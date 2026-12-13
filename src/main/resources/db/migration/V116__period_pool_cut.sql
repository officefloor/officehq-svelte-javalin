-- Each pool member's cut for a closed or soft-closed period, fixed at the moment it was closed (the
-- cut as it stood then, whatever the period's to-date). member_key is the pool's name and the
-- member's person id or "pool:" and the member pool's name; a member with no cut then has no row.
-- Reopening the period removes its rows, making its cuts live again.
CREATE TABLE period_pool_cut (
    sheet_id   VARCHAR(200)   NOT NULL,
    period_id  BIGINT         NOT NULL REFERENCES period (id),
    member_key VARCHAR(1000)  NOT NULL,
    cut        DECIMAL(16, 2) NOT NULL,
    PRIMARY KEY (period_id, member_key)
);
