-- A claim's comments, oldest first: who wrote each, on the sheet's today then, and its text.
CREATE TABLE claim_comment (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id     BIGINT NOT NULL,
    by_user      VARCHAR(200) NOT NULL,
    comment_date DATE NOT NULL,
    text         VARCHAR(2000) NOT NULL
);
