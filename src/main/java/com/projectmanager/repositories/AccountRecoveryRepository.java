package com.projectmanager.repositories;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRecoveryRepository {
    private final JdbcTemplate jdbc;

    public AccountRecoveryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Attempts(int failures, long lockedUntil) { }

    public Attempts attempts() {
        List<Attempts> rows = jdbc.query("SELECT failures,locked_until FROM recovery_attempts WHERE singleton=1",
                (r, n) -> new Attempts(r.getInt(1), r.getLong(2)));
        return rows.isEmpty() ? new Attempts(0, 0) : rows.getFirst();
    }

    public void attempts(int failures, long lockedUntil) {
        jdbc.update("MERGE INTO recovery_attempts (singleton,failures,locked_until) KEY(singleton) VALUES(1,?,?)", failures, lockedUntil);
    }

    public int count(String username) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM owner_recovery_codes WHERE username=?", Integer.class, username);
    }

    public void replace(String username, List<String> hashes) {
        jdbc.update("DELETE FROM owner_recovery_codes WHERE username=?", username);
        for (String hash : hashes) {
            jdbc.update("INSERT INTO owner_recovery_codes (username,code_hash) VALUES(?,?)", username, hash);
        }
    }

    public boolean consume(String username, String hash) {
        return jdbc.update("DELETE FROM owner_recovery_codes WHERE username=? AND code_hash=?", username, hash) == 1;
    }
}
