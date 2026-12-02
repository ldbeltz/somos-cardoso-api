ALTER TABLE musical_bingos ADD COLUMN region_filter VARCHAR(32) NULL;

-- Reset category points only for rooms that previously scored by region.
DELETE s FROM musical_bingo_scores s JOIN musical_bingos b ON b.id = s.bingo_id
WHERE b.type = 'REGIONS';

-- Retain all rounds, including active rounds, under their song's year range.
UPDATE musical_bingo_rounds r
JOIN musical_bingos b ON b.id = r.bingo_id
JOIN songs s ON s.id = r.song_id
SET r.bucket = CASE
    WHEN s.release_year < 1970 THEN 'UP_TO_1969'
    WHEN s.release_year < 1990 THEN '1970_1989'
    WHEN s.release_year < 2010 THEN '1990_2009'
    ELSE '2010_PLUS' END
WHERE b.type = 'REGIONS';

UPDATE musical_bingos SET type = 'YEARS' WHERE type = 'REGIONS';
