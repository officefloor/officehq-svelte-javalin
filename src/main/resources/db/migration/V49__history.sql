-- The history a statement taken as of a date reads: what the store held at the end of that date,
-- counting every change made while the sheet's today was on or before it. Each record keeps a state
-- as it stood after a change, stamped with the sheet's today when the change was made (made_on); the
-- state as of a date is the last record (by id) made on or before it. A record is written only when
-- the state moved since the last one. The store is built from empty on every start, so nothing older
-- needs carrying over.

-- A claim's figures as they stood: who it belongs to, its amount, date, status, fixed due, the
-- statement binding, due-by, deferral and the date it rounds by.
CREATE TABLE claim_history (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id       VARCHAR(200)   NOT NULL,
    claim_id       BIGINT         NOT NULL,
    made_on        DATE           NOT NULL,
    person_id      BIGINT         NOT NULL,
    amount         DECIMAL(14, 2) NOT NULL,
    claim_date     DATE           NOT NULL,
    status         VARCHAR(20)    NOT NULL,
    due            DECIMAL(14, 2),
    stated         BOOLEAN        NOT NULL,
    stated_due     DECIMAL(14, 2),
    due_by         DATE           NOT NULL,
    deferred_until DATE,
    round_date     DATE           NOT NULL
);
CREATE INDEX claim_history_claim ON claim_history (sheet_id, claim_id, id);

-- A person as they stood: their retirement date, their dated grades and their holds, each written as
-- text (see History). The first record of a person is the day they were added.
CREATE TABLE person_history (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200)  NOT NULL,
    person_id    BIGINT        NOT NULL,
    made_on      DATE          NOT NULL,
    retired_from DATE,
    grades       VARCHAR(4000) NOT NULL,
    holds        VARCHAR(4000) NOT NULL
);
CREATE INDEX person_history_person ON person_history (sheet_id, person_id, id);

-- A sheet's rates, and its dated settings with its policy date, as they stood, written as text.
CREATE TABLE sheet_history (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)   NOT NULL,
    kind     VARCHAR(20)    NOT NULL CHECK (kind IN ('rates', 'settings')),
    made_on  DATE           NOT NULL,
    state    VARCHAR(20000) NOT NULL
);
CREATE INDEX sheet_history_sheet ON sheet_history (sheet_id, kind, id);
