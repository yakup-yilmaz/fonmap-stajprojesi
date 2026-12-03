
ALTER TABLE instruments ADD COLUMN IF NOT EXISTS currency VARCHAR(3) NOT NULL DEFAULT 'TRY';

ALTER TABLE instrument_aliases ADD COLUMN IF NOT EXISTS match_confidence DECIMAL(3,2);

ALTER TABLE market_holidays DROP COLUMN IF EXISTS description;
