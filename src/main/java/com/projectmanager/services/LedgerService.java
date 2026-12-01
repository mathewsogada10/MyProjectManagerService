package com.projectmanager.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.projectmanager.models.Category;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.DomainRules;
import com.projectmanager.utilities.JsonCodec;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LedgerService {
    private final FinancialRepository repository;
    private final ObjectMapper mapper;
    private final JsonCodec json;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public LedgerService(FinancialRepository repository, ObjectMapper mapper, JsonCodec json,
            TransactionTemplate transactions, Clock clock) {
        this.repository = repository;
        this.mapper = mapper;
        this.json = json;
        this.transactions = transactions;
        this.clock = clock;
    }

    public record Setup(String username, String password, String name, String currency, String timezone) { }

    public synchronized void setup(Setup input, PasswordEncoder encoder) {
        transactions.executeWithoutResult(status -> {
            if (repository.hasOwner()) {
                throw new DomainException(HttpStatus.CONFLICT, "This installation already has an owner; sign in");
            }
            DomainRules.text(input.username(), 100, true, "Username");
            DomainRules.require(input.username().equals(input.username().trim()), "Username must not start or end with whitespace");
            DomainRules.require(input.password() != null && input.password().length() >= 12
                    && input.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72,
                    "Password must be at least 12 characters and at most 72 UTF-8 bytes");
            Workspace workspace = new Workspace(UUID.randomUUID().toString(), input.name(), input.currency(), input.timezone());
            DomainRules.workspace(workspace);
            repository.saveWorkspace(workspace);
            repository.saveOwner(input.username(), encoder.encode(input.password()));
            Instant now = clock.instant();
            for (String name : List.of("Sales", "Fares", "Milk and eggs", "Equipment services", "Other revenue")) {
                repository.save(new Category(UUID.randomUUID().toString(), 1, now, now, null, name, "REVENUE", true));
            }
            for (String name : List.of("Seed", "Fertilizer", "Land preparation", "Irrigation", "Harvesting", "Labour",
                    "Feed", "Veterinary care", "Breeding", "Fuel", "Servicing", "Insurance", "Driver/operator pay",
                    "Repairs", "Permits and fees", "Transport", "Other expense")) {
                repository.save(new Category(UUID.randomUUID().toString(), 1, now, now, null, name, "EXPENSE", true));
            }
        });
    }

    public synchronized Snapshot snapshot() {
        return repository.snapshot();
    }

    public synchronized <T> T atomic(Function<Snapshot, T> action) {
        return transactions.execute(status -> action.apply(repository.snapshot()));
    }

    public Workspace updateWorkspace(Workspace input) {
        return atomic(state -> {
            Workspace replacement = new Workspace(state.workspace().workspaceId(), input.name(), input.currency(), input.timezone());
            DomainRules.workspace(replacement);
            DomainRules.require(state.transactions().isEmpty() || replacement.currency().equals(state.workspace().currency()),
                    "Currency cannot change after recording financial entries, including deleted entries");
            DomainRules.validate(new Snapshot(replacement, state.projects(), state.categories(), state.transactions()), clock);
            repository.saveWorkspace(replacement);
            return replacement;
        });
    }

    public DomainRecord save(EntityKind kind, String id, ObjectNode body) {
        return atomic(state -> {
            DomainRecord previous = id == null ? null : find(state, kind, id);
            if (id != null && previous == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "Record not found");
            }
            if (previous != null && previous.deletedAt() != null) {
                throw new DomainException(HttpStatus.CONFLICT, "Record is deleted; use explicit transfer conflict resolution to restore it");
            }
            ObjectNode value = body.deepCopy();
            boolean confirmOutside = value.path("confirmOutsidePeriod").asBoolean(false);
            boolean confirmBasis = value.path("confirmBasisChange").asBoolean(false);
            String basisNote = value.path("basisChangeNote").asText("");
            value.remove(List.of("confirmOutsidePeriod", "confirmBasisChange", "basisChangeNote"));
            String recordId = id == null ? value.path("recordId").asText(UUID.randomUUID().toString()) : id;
            if (previous == null && find(state, kind, recordId) != null) {
                throw new DomainException(HttpStatus.CONFLICT, "This recordId already exists");
            }
            if (previous != null) {
                DomainRules.require(!value.hasNonNull("recordId") || recordId.equals(value.path("recordId").asText()), "recordId cannot change");
                if (value.path("revision").asLong(-1) != previous.revision()) {
                    throw new DomainException(HttpStatus.CONFLICT, "Record changed; refresh before saving");
                }
            }
            value.put("recordId", recordId);
            value.put("revision", previous == null ? 1 : previous.revision() + 1);
            value.put("createdAt", (previous == null ? clock.instant() : previous.createdAt()).toString());
            value.put("updatedAt", clock.instant().toString());
            value.putNull("deletedAt");
            normalize(value, kind);
            DomainRecord record = json.read(json.write(value), kind.type());
            if (record instanceof Project project && previous instanceof Project oldProject
                    && !Objects.equals(project.transportRecordingBasis(), oldProject.transportRecordingBasis())) {
                DomainRules.require(confirmBasis && !basisNote.isBlank(), "Changing transport basis requires confirmation and a dated explanatory note");
                DomainRules.text(basisNote, 500, true, "Basis change note");
                value.put("description", Objects.toString(project.description(), "") + "\n"
                        + LocalDate.now(clock.withZone(ZoneId.of(state.workspace().timezone()))) + " - Recording basis change: " + basisNote);
                record = json.read(json.write(value), kind.type());
            }
            if (record instanceof FinancialTransaction entry) {
                Project project = state.projects().stream().filter(p -> p.recordId().equals(entry.projectId())).findFirst()
                        .orElseThrow(() -> new DomainException("Choose an existing project"));
                DomainRules.require(previous != null || project.archivedAt() == null, "Restore an archived project before adding entries");
                Category category = state.categories().stream().filter(c -> c.recordId().equals(entry.categoryId())).findFirst()
                        .orElseThrow(() -> new DomainException("Choose an existing category"));
                DomainRules.require(category.active() || (previous instanceof FinancialTransaction oldEntry
                        && oldEntry.categoryId().equals(category.recordId())), "Choose an active category");
                if (entry.transactionDate() != null && (entry.transactionDate().isBefore(project.startDate())
                        || (project.endDate() != null && entry.transactionDate().isAfter(project.endDate())))) {
                    DomainRules.require(confirmOutside, "Confirm this receipt/payment is outside the project's operating period");
                }
            }
            Snapshot replacement = replacing(state, kind, record);
            DomainRules.validate(replacement, clock);
            repository.save(record);
            return record;
        });
    }

    private void normalize(ObjectNode value, EntityKind kind) {
        for (String field : List.of("reference", "notes", "quantity", "unit", "unitRate", "endDate", "archivedAt", "transportRecordingBasis")) {
            if (value.has(field) && value.get(field).isTextual() && value.get(field).asText().isEmpty()) {
                value.putNull(field);
            }
        }
        for (String field : List.of("amount", "quantity", "unitRate")) {
            JsonNode number = value.get(field);
            DomainRules.require(number == null || number.isNull() || number.isTextual(), field + " must be a decimal string");
        }
        if (kind == EntityKind.projects && !value.hasNonNull("description")) {
            value.put("description", "");
        }
    }

    public void delete(EntityKind kind, String id, long revision) {
        atomic(state -> {
            DomainRecord previous = find(state, kind, id);
            if (previous == null) {
                throw new DomainException(HttpStatus.NOT_FOUND, "Record not found");
            }
            if (previous.revision() != revision || previous.deletedAt() != null) {
                throw new DomainException(HttpStatus.CONFLICT, "Record changed/deleted; refresh before deleting");
            }
            if (kind == EntityKind.projects) {
                DomainRules.require(state.transactions().stream().noneMatch(t -> t.projectId().equals(id)), "Project has financial records; archive it instead");
            }
            DomainRules.require(kind != EntityKind.categories, "Deactivate categories rather than deleting them");
            ObjectNode value = mapper.valueToTree(previous);
            value.put("revision", revision + 1);
            value.put("updatedAt", clock.instant().toString());
            value.put("deletedAt", clock.instant().toString());
            DomainRecord record = json.read(json.write(value), kind.type());
            DomainRules.validate(replacing(state, kind, record), clock);
            repository.save(record);
            return null;
        });
    }

    public static DomainRecord find(Snapshot state, EntityKind kind, String id) {
        return state.records().stream().filter(r -> EntityKind.of(r) == kind && r.recordId().equals(id)).findFirst().orElse(null);
    }

    public static Snapshot replacing(Snapshot state, EntityKind kind, DomainRecord record) {
        List<Project> projects = new ArrayList<>(state.projects());
        List<Category> categories = new ArrayList<>(state.categories());
        List<FinancialTransaction> entries = new ArrayList<>(state.transactions());
        switch (kind) {
            case projects -> { projects.removeIf(p -> p.recordId().equals(record.recordId())); projects.add((Project) record); }
            case categories -> { categories.removeIf(c -> c.recordId().equals(record.recordId())); categories.add((Category) record); }
            case transactions -> { entries.removeIf(t -> t.recordId().equals(record.recordId())); entries.add((FinancialTransaction) record); }
        }
        return new Snapshot(state.workspace(), projects, categories, entries);
    }
}
