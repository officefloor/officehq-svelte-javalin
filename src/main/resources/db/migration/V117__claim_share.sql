-- A claim shared with other people on its sheet: each holder's share of the claim's due, in percent
-- (two decimals, more than 0.00; a claim's shares add up to at most 100.00). The holder's part is the
-- claim's due times their share divided by 100, rounded half to even; the claim's own person keeps the
-- rest. A line whose claim or holder is gone is ignored (read through a join on both).
CREATE TABLE claim_share (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    share DECIMAL(5, 2) NOT NULL,
    UNIQUE (claim_id, person_id)
);
CREATE INDEX claim_share_sheet ON claim_share (sheet_id, claim_id, id);
