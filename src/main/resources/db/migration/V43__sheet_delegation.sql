-- A steward delegating the steward role to a user for a from-date to a to-date, inclusive, by the
-- sheet's today. The id orders the delegations by when they were made: the newest one in force wins.
CREATE TABLE sheet_delegation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    user_name VARCHAR(200) NOT NULL,
    from_date DATE NOT NULL,
    to_date DATE NOT NULL,
    delegated_by VARCHAR(200) NOT NULL
);
CREATE INDEX sheet_delegation_user ON sheet_delegation (sheet_id, user_name);
