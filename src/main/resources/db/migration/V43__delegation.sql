-- Delegations of the steward role: a steward (delegated_by) lets a user act as a steward while the
-- sheet's today is from from_date to to_date, both inclusive.
CREATE TABLE sheet_delegation (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name    VARCHAR(200) NOT NULL,
    from_date    DATE         NOT NULL,
    to_date      DATE         NOT NULL,
    delegated_by VARCHAR(200) NOT NULL,
    CHECK (to_date >= from_date)
);
