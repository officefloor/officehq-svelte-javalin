-- A person's approver: a user name who may approve or reject the person's PENDING claims as a
-- steward may. A person has at most one approver; setting it again replaces it, blank removes it.
CREATE TABLE person_approver (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id  BIGINT       NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    user_name  VARCHAR(200) NOT NULL,
    UNIQUE (person_id)
);
CREATE INDEX person_approver_sheet ON person_approver (sheet_id);
