-- A rate may be up to 8 digits before its two decimals.
ALTER TABLE rate ALTER COLUMN pct DECIMAL(10, 2);
ALTER TABLE rate_version ALTER COLUMN pct DECIMAL(10, 2);
