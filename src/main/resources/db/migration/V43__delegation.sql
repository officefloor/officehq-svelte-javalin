-- A steward's delegation of the steward role to a user for a from-date to a to-date, inclusive.
-- While the sheet's today is inside the range the user acts as a steward, and every change the
-- user makes is audited for the delegating steward (the latest delegation in force wins).
CREATE TABLE delegation (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name  VARCHAR(200) NOT NULL,
    from_date  DATE         NOT NULL,
    to_date    DATE         NOT NULL,
    steward    VARCHAR(200) NOT NULL
);
CREATE INDEX delegation_sheet ON delegation (sheet_id, user_name);
