-- Both modes use the existing VARCHAR type and score category columns.
-- Preserve the year-range default for inserts that omit the game mode.
ALTER TABLE musical_bingos ALTER COLUMN type SET DEFAULT 'YEARS';
