-- A claim's comments, oldest first (by id): each with the user who wrote it and the sheet's today
-- when it was written.
CREATE TABLE claim_comment (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT        NOT NULL REFERENCES claim (id),
    by_user  VARCHAR(200)  NOT NULL,
    on_date  DATE          NOT NULL,
    body     VARCHAR(1000) NOT NULL
);

CREATE TRIGGER claim_comment_history AFTER INSERT, UPDATE, DELETE ON claim_comment FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
