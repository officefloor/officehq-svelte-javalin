-- The columns of the people list each user name has switched off; kept per user, across sheets.
-- A column not listed is shown.
CREATE TABLE user_hidden_column (
    user_name VARCHAR(200) NOT NULL,
    column_key VARCHAR(40) NOT NULL,
    PRIMARY KEY (user_name, column_key)
);
