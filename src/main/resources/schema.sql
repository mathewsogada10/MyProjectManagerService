CREATE TABLE IF NOT EXISTS workspace (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), payload CLOB NOT NULL);
CREATE TABLE IF NOT EXISTS app_owner (username VARCHAR(100) PRIMARY KEY, password_hash VARCHAR(100) NOT NULL);
CREATE TABLE IF NOT EXISTS owner_recovery_codes (username VARCHAR(100) NOT NULL REFERENCES app_owner(username) ON DELETE CASCADE, code_hash VARCHAR(64) PRIMARY KEY);
CREATE TABLE IF NOT EXISTS recovery_attempts (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), failures INTEGER NOT NULL, locked_until BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS financial_records (kind VARCHAR(20) NOT NULL, record_id VARCHAR(36) NOT NULL, revision BIGINT NOT NULL, payload CLOB NOT NULL, PRIMARY KEY (kind, record_id));
