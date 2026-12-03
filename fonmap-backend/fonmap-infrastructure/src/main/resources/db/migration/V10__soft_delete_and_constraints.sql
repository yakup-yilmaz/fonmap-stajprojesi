-- V10__soft_delete_and_constraints.sql
-- Faz 3: Fon Soft Delete / Hard Delete altyapısı, şema kısıtı hizalaması ve ShedLock tablosu

-- 1. funds tablosuna soft-delete sütunları ve bileşik indeks
ALTER TABLE funds ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;
ALTER TABLE funds ADD COLUMN IF NOT EXISTS deleted_by VARCHAR(100);
CREATE INDEX IF NOT EXISTS idx_funds_active_deleted_order
    ON funds (is_active, deleted_at, display_order);

UPDATE funds
SET deleted_at = COALESCE(updated_at, created_at, CURRENT_TIMESTAMP),
    deleted_by = 'legacy-archive'
WHERE is_active = false AND deleted_at IS NULL;

-- 2. fund_reports SHA-256 tekilliğini fon kapsamına alma (aynı PDF başka fonla çakışmasın / tekrar yüklenebilsin)
ALTER TABLE fund_reports DROP CONSTRAINT IF EXISTS fund_reports_pdf_sha256_key;
ALTER TABLE fund_reports DROP CONSTRAINT IF EXISTS uq_fund_reports_fund_sha256;
ALTER TABLE fund_reports ADD CONSTRAINT uq_fund_reports_fund_sha256 UNIQUE (fund_id, pdf_sha256);

-- 3. estimate_details kısa pozisyon ve yüksek hassasiyetli ağırlık uyumu
ALTER TABLE estimate_details ADD COLUMN IF NOT EXISTS is_short BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE estimate_details ALTER COLUMN effective_weight TYPE NUMERIC(8,6);

-- 4. 2027 BIST resmi tatil takvimi
INSERT INTO market_holidays (holiday_date, is_half_day)
VALUES
    ('2027-01-01', false),
    ('2027-03-08', true),
    ('2027-03-09', false),
    ('2027-03-10', false),
    ('2027-03-11', false),
    ('2027-04-23', false),
    ('2027-05-01', false),
    ('2027-05-15', true),
    ('2027-05-16', false),
    ('2027-05-17', false),
    ('2027-05-18', false),
    ('2027-05-19', false),
    ('2027-07-15', false),
    ('2027-08-30', false),
    ('2027-10-28', true),
    ('2027-10-29', false)
ON CONFLICT (holiday_date) DO NOTHING;

-- 5. V2'deki 56 karakterli geçersiz BCrypt hash'ini geçerli 60 karakterli 'admin123' hash'i ile güncelle
UPDATE admin_users
SET password_hash = '$2a$10$oJFZsWErwDxApPlv/OAaRuxpMmPdJ1Dz.Z316PrxDkkNMSE4JXOJi',
    updated_at = CURRENT_TIMESTAMP
WHERE username = 'admin' AND length(password_hash) <> 60;

-- 6. Zamanlanmış görevler için ShedLock dağıtık kilit tablosu
CREATE TABLE IF NOT EXISTS shedlock (
    name VARCHAR(64) NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP NOT NULL,
    locked_at TIMESTAMP NOT NULL,
    locked_by VARCHAR(255) NOT NULL
);
