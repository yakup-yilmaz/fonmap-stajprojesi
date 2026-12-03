-- V12__remove_showcase_seed_data.sql
-- V9 vitrin tohum verileri dahil mevcut tüm fon ve bağlı kayıtları temizler.
-- Sistem boş vitrinle açılır; enstrüman kataloğu, admin kullanıcıları, tatil takvimi ve denetim kayıtları korunur.

DELETE FROM estimate_details;
DELETE FROM estimate_runs;
DELETE FROM daily_holding_drifts;
DELETE FROM holdings;
DELETE FROM fund_snapshots;
DELETE FROM fund_reports;
DELETE FROM reconciliation_results;
DELETE FROM funds;
