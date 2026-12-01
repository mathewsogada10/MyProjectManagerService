package com.projectmanager.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.FinancialReport;
import com.projectmanager.models.ReportFilter;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.DomainRules;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class TransferService {
    public record Row(String entity, String recordId, String title, String action) { }
    public record Totals(String revenue, String expenses, String netProfit) { }
    public record Preview(List<Row> rows, Map<String, Integer> counts, boolean workspaceConflict,
            boolean canAdopt, Workspace workspace, Totals projected, String projectedWarning) { }
    public record ImportResult(int created, int unchanged, int updated, int deleted) { }

    private final TransferCodec codec;
    private final LedgerService ledger;
    private final FinancialRepository repository;
    private final ReportService reports;
    private final ObjectMapper mapper;
    private final Clock clock;

    public TransferService(TransferCodec codec, LedgerService ledger, FinancialRepository repository,
            ReportService reports, ObjectMapper mapper, Clock clock) {
        this.codec = codec;
        this.ledger = ledger;
        this.repository = repository;
        this.reports = reports;
        this.mapper = mapper;
        this.clock = clock;
    }

    public byte[] export(String format) {
        return codec.encode(ledger.snapshot(), format);
    }

    public Preview preview(byte[] bytes) {
        Snapshot incoming = codec.decode(bytes);
        Snapshot destination = ledger.snapshot();
        boolean conflict = !destination.workspace().workspaceId().equals(incoming.workspace().workspaceId());
        boolean canAdopt = destination.projects().isEmpty() && destination.transactions().isEmpty();
        if (!conflict) {
            DomainRules.require(destination.workspace().currency().equals(incoming.workspace().currency()), "Transfer currency differs from this workspace");
        }
        Snapshot base = conflict && canAdopt ? empty(incoming.workspace()) : destination;
        List<Row> rows = rows(base, incoming);
        Map<String, String> allIncoming = new LinkedHashMap<>();
        rows.forEach(row -> allIncoming.put(row.entity() + ":" + row.recordId(), "INCOMING"));
        Snapshot projected = merge(base, incoming, allIncoming);
        Totals totals = null;
        String warning = null;
        try {
            DomainRules.validate(projected, clock);
            FinancialReport report = reports.report(projected, ReportFilter.parse(Map.of()));
            totals = new Totals(report.revenue(), report.expenses(), report.netProfit());
        } catch (DomainException e) {
            warning = "The all-incoming projection is invalid: " + e.getMessage()
                    + ". Resolve conflicts before importing; totals cannot be projected for this state.";
        }
        Map<String, Integer> counts = new LinkedHashMap<>(Map.of("new", 0, "identical", 0, "conflict", 0, "deleted", 0));
        rows.forEach(row -> counts.compute(switch (row.action()) {
            case "NEW" -> "new";
            case "IDENTICAL" -> "identical";
            case "DELETE" -> "deleted";
            default -> "conflict";
        }, (key, value) -> value + 1));
        return new Preview(rows, counts, conflict, canAdopt, incoming.workspace(), totals, warning);
    }

    public ImportResult importData(byte[] bytes, Map<String, String> choices, boolean adoptWorkspace) {
        Snapshot incoming = codec.decode(bytes);
        return ledger.atomic(destination -> {
            boolean different = !destination.workspace().workspaceId().equals(incoming.workspace().workspaceId());
            if (different) {
                DomainRules.require(adoptWorkspace && destination.projects().isEmpty() && destination.transactions().isEmpty(),
                        "Different workspace: explicitly adopt only into an installation with no projects/transactions; otherwise use a separate installation");
            } else {
                DomainRules.require(destination.workspace().currency().equals(incoming.workspace().currency()), "Transfer currency mismatch");
            }
            Snapshot base = different ? empty(incoming.workspace()) : destination;
            List<Row> rows = rows(base, incoming);
            for (Row row : rows) {
                String choice = choices.get(row.entity() + ":" + row.recordId());
                if ("CONFLICT".equals(row.action()) || "DELETE".equals(row.action())) {
                    DomainRules.require("KEEP".equals(choice) || "INCOMING".equals(choice), "Choose Keep destination or Use incoming for " + row.entity() + ":" + row.recordId());
                }
            }
            Snapshot merged = merge(base, incoming, choices);
            DomainRules.validate(merged, clock);
            int created = 0;
            int unchanged = 0;
            int updated = 0;
            int deleted = 0;
            for (Row row : rows) {
                boolean keep = "KEEP".equals(choices.get(row.entity() + ":" + row.recordId()));
                if ("IDENTICAL".equals(row.action()) || keep) {
                    unchanged++;
                } else if ("NEW".equals(row.action())) {
                    created++;
                } else if ("DELETE".equals(row.action())) {
                    deleted++;
                } else {
                    updated++;
                }
            }
            repository.replace(merged);
            return new ImportResult(created, unchanged, updated, deleted);
        });
    }

    private Snapshot empty(Workspace workspace) {
        return new Snapshot(workspace, List.of(), List.of(), List.of());
    }

    private List<Row> rows(Snapshot destination, Snapshot incoming) {
        List<Row> result = new ArrayList<>();
        Map<String, DomainRecord> existing = index(destination);
        for (DomainRecord record : incoming.records()) {
            EntityKind kind = EntityKind.of(record);
            DomainRecord old = existing.get(kind.name() + ":" + record.recordId());
            String action = old != null && mapper.valueToTree(old).equals(mapper.valueToTree(record)) ? "IDENTICAL"
                    : record.deletedAt() != null ? "DELETE" : old == null ? "NEW" : "CONFLICT";
            String title = mapper.valueToTree(record).path(kind == EntityKind.categories ? "name" : "title").asText(record.recordId());
            result.add(new Row(kind.name(), record.recordId(), title, action));
        }
        return result;
    }

    private Snapshot merge(Snapshot base, Snapshot incoming, Map<String, String> choices) {
        Map<String, DomainRecord> result = index(base);
        for (DomainRecord record : incoming.records()) {
            EntityKind kind = EntityKind.of(record);
            String key = kind.name() + ":" + record.recordId();
            DomainRecord old = result.get(key);
            String choice = choices.get(key);
            if (!"KEEP".equals(choice) && (old == null || !mapper.valueToTree(old).equals(mapper.valueToTree(record)))) {
                result.put(key, record);
            }
        }
        return new Snapshot(base.workspace(), result.values().stream().filter(com.projectmanager.models.Project.class::isInstance)
                .map(com.projectmanager.models.Project.class::cast).toList(),
                result.values().stream().filter(com.projectmanager.models.Category.class::isInstance).map(com.projectmanager.models.Category.class::cast).toList(),
                result.values().stream().filter(com.projectmanager.models.FinancialTransaction.class::isInstance).map(com.projectmanager.models.FinancialTransaction.class::cast).toList());
    }

    private Map<String, DomainRecord> index(Snapshot state) {
        Map<String, DomainRecord> result = new LinkedHashMap<>();
        state.records().forEach(record -> result.put(EntityKind.of(record).name() + ":" + record.recordId(), record));
        return result;
    }
}
