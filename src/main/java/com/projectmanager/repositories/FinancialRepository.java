package com.projectmanager.repositories;

import com.projectmanager.models.Category;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import com.projectmanager.utilities.JsonCodec;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class FinancialRepository {
    private final JdbcTemplate jdbc;
    private final JsonCodec json;

    public FinancialRepository(JdbcTemplate jdbc, JsonCodec json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Workspace> workspace() {
        return jdbc.query("SELECT payload FROM workspace WHERE singleton=1",
                (r, n) -> json.read(r.getString(1), Workspace.class)).stream().findFirst();
    }

    public void saveWorkspace(Workspace workspace) {
        jdbc.update("MERGE INTO workspace (singleton,payload) KEY(singleton) VALUES(1,?)", json.write(workspace));
    }

    public Snapshot snapshot() {
        return new Snapshot(workspace().orElseThrow(), list(EntityKind.projects, Project.class),
                list(EntityKind.categories, Category.class), list(EntityKind.transactions, FinancialTransaction.class));
    }

    private <T> List<T> list(EntityKind kind, Class<T> type) {
        return jdbc.query("SELECT payload FROM financial_records WHERE kind=? ORDER BY record_id",
                (r, n) -> json.read(r.getString(1), type), kind.name());
    }

    public void save(DomainRecord record) {
        jdbc.update("MERGE INTO financial_records (kind,record_id,revision,payload) KEY(kind,record_id) VALUES(?,?,?,?)",
                EntityKind.of(record).name(), record.recordId(), record.revision(), json.write(record));
    }

    public void replace(Snapshot state) {
        jdbc.update("DELETE FROM financial_records");
        saveWorkspace(state.workspace());
        state.records().forEach(this::save);
    }

    public boolean hasOwner() {
        return !jdbc.queryForList("SELECT username FROM app_owner", String.class).isEmpty();
    }

    public Optional<String> passwordHash(String username) {
        return jdbc.query("SELECT password_hash FROM app_owner WHERE username=?",
                (r, n) -> r.getString(1), username).stream().findFirst();
    }

    public void saveOwner(String username, String passwordHash) {
        jdbc.update("INSERT INTO app_owner (username,password_hash) VALUES(?,?)", username, passwordHash);
    }

    public Optional<String> ownerUsername() {
        return jdbc.queryForList("SELECT username FROM app_owner", String.class).stream().findFirst();
    }

    public void updatePassword(String username, String hash) {
        if (jdbc.update("UPDATE app_owner SET password_hash=? WHERE username=?", hash, username) != 1) {
            throw new IllegalStateException("Owner account no longer exists");
        }
    }
}
