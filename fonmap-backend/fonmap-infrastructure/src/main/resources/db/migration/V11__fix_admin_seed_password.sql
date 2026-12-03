-- ============================================================================
-- V11: V2'deki gecersiz placeholder admin sifre hash'ini dogrudan hedefle
-- (V2 hash'i 60 karakter oldugu icin V10'daki length <> 60 kosulu 0 satir guncelliyordu)
-- ============================================================================
UPDATE admin_users
SET password_hash = '$2a$10$oJFZsWErwDxApPlv/OAaRuxpMmPdJ1Dz.Z316PrxDkkNMSE4JXOJi',
    updated_at = CURRENT_TIMESTAMP
WHERE username = 'admin'
  AND password_hash = '$2a$10$X.aHh3eJ0Vf1Y.9U8Z4Rje/0T/6R7B.8N9Z7P/0Q.0T0Z9Z0T0Z9Z';
