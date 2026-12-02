CREATE TABLE musical_bingo_regions (
    bingo_id BIGINT NOT NULL,
    region VARCHAR(32) NOT NULL,
    PRIMARY KEY (bingo_id, region),
    CONSTRAINT fk_bingo_regions_room FOREIGN KEY (bingo_id) REFERENCES musical_bingos(id) ON DELETE CASCADE
);

-- Preserve filters on existing rooms. Empty collections continue to mean all regions.
INSERT INTO musical_bingo_regions (bingo_id, region)
SELECT id, region_filter FROM musical_bingos WHERE region_filter IS NOT NULL;
