-- A steward's delegation of the steward role to a user name, from a from-date to a to-date
-- inclusive (by the sheet's today). Rows are kept in the order they were made (id).
CREATE TABLE sheet_delegation (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name  VARCHAR(200) NOT NULL,
    from_date  DATE         NOT NULL,
    to_date    DATE         NOT NULL,
    by_user    VARCHAR(200) NOT NULL,
    CHECK (to_date >= from_date)
);
CREATE INDEX sheet_delegation_user ON sheet_delegation (sheet_id, user_name, id);
