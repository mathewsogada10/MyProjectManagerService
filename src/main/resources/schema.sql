CREATE TABLE IF NOT EXISTS workspace (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), payload CLOB NOT NULL);
CREATE TABLE IF NOT EXISTS app_owner (username VARCHAR(100) PRIMARY KEY, password_hash VARCHAR(100) NOT NULL);
CREATE TABLE IF NOT EXISTS financial_records (kind VARCHAR(20) NOT NULL, record_id VARCHAR(36) NOT NULL, revision BIGINT NOT NULL, payload CLOB NOT NULL, PRIMARY KEY (kind, record_id));
