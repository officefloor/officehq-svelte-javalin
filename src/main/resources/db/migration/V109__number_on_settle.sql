-- A claim is numbered when it is settled or approved, not when it is opened: an OPEN, PENDING or REVIEW
-- claim has no number, and settlement gives it the next number in its sequence (sheet-wide by fiscal
-- year, or per period, by the sheet's today and the claim's due-by at the time). A claim split off,
-- moved or re-dated before settlement has none to keep; a voided settled claim keeps its number.
-- Numbers already given stay as they are.
COMMENT ON COLUMN claim.claim_number IS 'Given at settlement (or approval); null until then';
