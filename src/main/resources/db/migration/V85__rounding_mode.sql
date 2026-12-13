-- The rounding mode: a dated setting (key 'rounding' in setting_value, value 'half-up' or 'half-even';
-- a null value is one cleared: none). A claim with a rounding mode in force on the date it rounds by
-- rounds its live figures by that mode; one with none in force rounds as the policy date says.
-- No column is needed: the value is kept in setting_value like the floor.
SELECT 1;
