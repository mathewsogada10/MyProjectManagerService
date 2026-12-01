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
import com.projectmanager.models.TransferManifest;
import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.DomainRules;
import com.projectmanager.utilities.JsonCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;
import org.sqlite.SQLiteConfig;

@Component
public class TransferCodec {
    public static final long FILE_LIMIT = 25L * 1024 * 1024;
    public static final long EXPANDED_LIMIT = 100L * 1024 * 1024;
    private static final int ROW_LIMIT = 100000;
    private static final List<String> COMMON = List.of("recordId", "revision", "createdAt", "updatedAt", "deletedAt");
    private static final Map<EntityKind, List<String>> FIELDS = Map.of(
            EntityKind.projects, List.of("projectType", "title", "description", "reference", "startDate", "endDate", "archivedAt", "transportRecordingBasis"),
            EntityKind.categories, List.of("name", "entryType", "active"),
            EntityKind.transactions, List.of("projectId", "type", "transactionDate", "title", "categoryId", "amount", "currency", "reference", "notes", "quantity", "unit", "unitRate"));
    private static final Set<String> ZIP_NAMES = Set.of("manifest.json", "projects.csv", "categories.csv", "transactions.csv");
    private final ObjectMapper mapper;
    private final JsonCodec json;
    private final Clock clock;

    public TransferCodec(ObjectMapper mapper, JsonCodec json, Clock clock) {
        this.mapper = mapper;
        this.json = json;
        this.clock = clock;
    }

    public byte[] encode(Snapshot state, String format) {
        DomainRules.validate(state, clock);
        TransferManifest manifest = new TransferManifest(1, UUID.randomUUID().toString(), state.workspace().workspaceId(),
                state.workspace().name(), state.workspace().currency(), state.workspace().timezone(), clock.instant(),
                "springboot", "decimal-string", Map.of("projects", state.projects().size(), "categories", state.categories().size(), "transactions", state.transactions().size()));
        DomainRules.require(state.records().size() <= ROW_LIMIT, "Transfer supports at most 100,000 records");
        byte[] result = switch (format) {
            case "csv" -> encodeCsv(state, manifest);
            case "sqlite" -> encodeSqlite(state, manifest);
            default -> throw new DomainException("Choose csv or sqlite transfer format");
        };
        DomainRules.require(result.length <= FILE_LIMIT, "Export exceeds the 25 MiB transfer limit; reduce the workspace size before transfer");
        return result;
    }

    private byte[] encodeCsv(Snapshot state, TransferManifest manifest) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(json.write(manifest).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (EntityKind kind : EntityKind.values()) {
                zip.putNextEntry(new ZipEntry(kind.name() + ".csv"));
                List<String> headers = headers(kind);
                CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(zip, StandardCharsets.UTF_8),
                        CSVFormat.RFC4180.builder().setHeader(headers.toArray(String[]::new)).get());
                for (DomainRecord record : state.records()) {
                    if (EntityKind.of(record) == kind) {
                        JsonNode node = mapper.valueToTree(record);
                        List<String> values = headers.stream().map(field -> node.path(field).isNull() ? "" : node.path(field).asText()).toList();
                        printer.printRecord(values);
                    }
                }
                printer.flush();
                zip.closeEntry();
            }
            zip.finish();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot generate CSV transfer", e);
        }
    }

    private byte[] encodeSqlite(Snapshot state, TransferManifest manifest) {
        Path temp = temporary();
        try {
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + temp); Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA user_version=1");
                statement.execute("CREATE TABLE metadata(key TEXT PRIMARY KEY,value TEXT NOT NULL)");
                try (PreparedStatement insert = connection.prepareStatement("INSERT INTO metadata VALUES('manifest',?)")) {
                    insert.setString(1, json.write(manifest));
                    insert.executeUpdate();
                }
                for (EntityKind kind : EntityKind.values()) {
                    statement.execute("CREATE TABLE " + kind.name() + "(recordId TEXT PRIMARY KEY,payload TEXT NOT NULL)");
                    try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + kind.name() + " VALUES(?,?)")) {
                        for (DomainRecord record : state.records()) {
                            if (EntityKind.of(record) == kind) {
                                insert.setString(1, record.recordId());
                                insert.setString(2, json.write(record));
                                insert.addBatch();
                            }
                        }
                        insert.executeBatch();
                    }
                }
            }
            return Files.readAllBytes(temp);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Cannot generate SQLite transfer", e);
        } finally {
            remove(temp);
        }
    }

    public Snapshot decode(byte[] file) {
        DomainRules.require(file.length > 0 && file.length <= FILE_LIMIT, "Transfer must contain data and be at most 25 MiB");
        if (file.length >= 16 && new String(file, 0, 16, StandardCharsets.US_ASCII).equals("SQLite format 3\0")) {
            return decodeSqlite(file);
        }
        DomainRules.require(file.length >= 2 && file[0] == 'P' && file[1] == 'K', "Choose a canonical CSV ZIP or SQLite transfer");
        return decodeCsv(file);
    }

    private Snapshot decodeCsv(byte[] file) {
        Map<String, byte[]> parts = new HashMap<>();
        long expanded = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                DomainRules.require(!entry.isDirectory() && ZIP_NAMES.contains(name) && !parts.containsKey(name), "Unknown, duplicate or unsafe ZIP entry: " + name);
                byte[] content = bounded(zip, EXPANDED_LIMIT - expanded);
                expanded += content.length;
                parts.put(name, content);
            }
        } catch (IOException e) {
            throw new DomainException("Corrupt CSV ZIP: " + e.getMessage());
        }
        DomainRules.require(parts.keySet().equals(ZIP_NAMES), "Transfer must contain manifest.json and all three entity CSV files");
        TransferManifest manifest = manifest(new String(parts.get("manifest.json"), StandardCharsets.UTF_8));
        Map<EntityKind, List<DomainRecord>> records = new LinkedHashMap<>();
        for (EntityKind kind : EntityKind.values()) {
            List<DomainRecord> rows = new ArrayList<>();
            try (CSVParser csv = CSVParser.parse(new StringReader(new String(parts.get(kind.name() + ".csv"), StandardCharsets.UTF_8)),
                    CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get())) {
                DomainRules.require(csv.getHeaderNames().equals(headers(kind)), kind + ": missing, duplicate, reordered or unknown CSV headers");
                for (CSVRecord row : csv) {
                    DomainRules.require(rows.size() < ROW_LIMIT && row.size() == headers(kind).size(), kind + " row " + row.getRecordNumber() + ": invalid column/row count");
                    ObjectNode node = mapper.createObjectNode();
                    for (String field : headers(kind)) {
                        String value = row.get(field);
                        if ("revision".equals(field)) {
                            try {
                                node.put(field, Long.parseLong(value));
                            } catch (NumberFormatException e) {
                                throw new DomainException(kind + " row " + row.getRecordNumber() + ": invalid revision");
                            }
                        } else if ("active".equals(field)) {
                            DomainRules.require(Set.of("true", "false").contains(value), "Category active must be true or false");
                            node.put(field, Boolean.parseBoolean(value));
                        } else if (value.isEmpty() && !"description".equals(field)) {
                            node.putNull(field);
                        } else {
                            node.put(field, value);
                        }
                    }
                    rows.add(readRecord(kind, node, "CSV row " + row.getRecordNumber()));
                }
            } catch (IOException e) {
                throw new DomainException("Cannot read " + kind + " CSV: " + e.getMessage());
            }
            records.put(kind, rows);
        }
        return assemble(manifest, records);
    }

    private Snapshot decodeSqlite(byte[] file) {
        Path temp = temporary();
        try {
            Files.write(temp, file);
            SQLiteConfig config = new SQLiteConfig();
            config.setReadOnly(true);
            config.enableLoadExtension(false);
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:file:" + temp.toAbsolutePath() + "?mode=ro", config.toProperties());
                    Statement statement = connection.createStatement()) {
                try (ResultSet version = statement.executeQuery("PRAGMA user_version")) {
                    DomainRules.require(version.next() && version.getInt(1) == 1, "Unsupported SQLite schema version");
                }
                Set<String> tables = new HashSet<>();
                try (ResultSet schema = statement.executeQuery("SELECT name,type,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'")) {
                    while (schema.next()) {
                        String sql = schema.getString("sql");
                        DomainRules.require("table".equals(schema.getString("type")) && sql != null
                                && !sql.toUpperCase(java.util.Locale.ROOT).contains("VIRTUAL"), "Transfer must not contain triggers, views or virtual tables");
                        tables.add(schema.getString("name"));
                    }
                }
                DomainRules.require(tables.equals(Set.of("metadata", "projects", "categories", "transactions")), "Unexpected or missing SQLite transfer tables");
                for (String table : tables) {
                    List<String> columns = new ArrayList<>();
                    try (ResultSet info = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
                        while (info.next()) {
                            columns.add(info.getString("name"));
                        }
                    }
                    DomainRules.require(columns.equals("metadata".equals(table) ? List.of("key", "value") : List.of("recordId", "payload")), "Invalid SQLite columns in " + table);
                }
                TransferManifest manifest;
                try (ResultSet metadata = statement.executeQuery("SELECT key,value FROM metadata")) {
                    DomainRules.require(metadata.next() && "manifest".equals(metadata.getString(1)), "Missing SQLite manifest");
                    manifest = manifest(metadata.getString(2));
                    DomainRules.require(!metadata.next(), "Unexpected metadata rows");
                }
                Map<EntityKind, List<DomainRecord>> records = new LinkedHashMap<>();
                for (EntityKind kind : EntityKind.values()) {
                    List<DomainRecord> rows = new ArrayList<>();
                    try (ResultSet result = statement.executeQuery("SELECT recordId,payload FROM " + kind.name())) {
                        while (result.next()) {
                            DomainRules.require(rows.size() < ROW_LIMIT, "Too many SQLite records");
                            ObjectNode node = json.read(result.getString(2), ObjectNode.class);
                            DomainRules.require(result.getString(1).equals(node.path("recordId").asText()), "SQLite recordId/payload mismatch");
                            rows.add(readRecord(kind, node, "SQLite " + result.getString(1)));
                        }
                    }
                    records.put(kind, rows);
                }
                return assemble(manifest, records);
            }
        } catch (IOException | SQLException e) {
            throw new DomainException("Cannot read SQLite transfer: " + e.getMessage());
        } finally {
            remove(temp);
        }
    }

    private DomainRecord readRecord(EntityKind kind, ObjectNode node, String location) {
        DomainRules.require(node.size() == headers(kind).size(), location + ": missing or unexpected fields");
        for (String field : headers(kind)) {
            DomainRules.require(node.has(field), location + ": missing " + field);
            if ("revision".equals(field)) {
                DomainRules.require(node.get(field).isIntegralNumber() && node.get(field).canConvertToLong(), location + ": revision must be an integer");
            } else if ("active".equals(field)) {
                DomainRules.require(node.get(field).isBoolean(), location + ": active must be boolean");
            } else {
                DomainRules.require(node.get(field).isNull() || node.get(field).isTextual(), location + ": " + field + " must be text/null");
            }
        }
        return json.read(json.write(node), kind.type());
    }

    private TransferManifest manifest(String value) {
        TransferManifest manifest = json.read(value, TransferManifest.class);
        DomainRules.require(manifest.schemaVersion() == 1 && "decimal-string".equals(manifest.amountRepresentation()), "Unsupported transfer schema/amount representation");
        DomainRules.uuid(manifest.exportId(), "exportId");
        DomainRules.workspace(manifest.workspace());
        DomainRules.require(manifest.exportedAt() != null && manifest.platform() != null && manifest.counts() != null
                && manifest.counts().keySet().equals(Set.of("projects", "categories", "transactions")), "Invalid manifest fields/counts");
        return manifest;
    }

    private Snapshot assemble(TransferManifest manifest, Map<EntityKind, List<DomainRecord>> records) {
        int total = records.values().stream().mapToInt(List::size).sum();
        DomainRules.require(total <= ROW_LIMIT, "Transfer supports at most 100,000 records");
        for (EntityKind kind : EntityKind.values()) {
            DomainRules.require(Integer.valueOf(records.get(kind).size()).equals(manifest.counts().get(kind.name())), "Manifest row count mismatch for " + kind);
        }
        Snapshot state = new Snapshot(manifest.workspace(), records.get(EntityKind.projects).stream().map(Project.class::cast).toList(),
                records.get(EntityKind.categories).stream().map(Category.class::cast).toList(),
                records.get(EntityKind.transactions).stream().map(FinancialTransaction.class::cast).toList());
        DomainRules.validate(state, clock);
        return state;
    }

    public static List<String> headers(EntityKind kind) {
        List<String> fields = new ArrayList<>(COMMON);
        fields.addAll(FIELDS.get(kind));
        return fields;
    }

    private byte[] bounded(InputStream stream, long max) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        long total = 0;
        while ((read = stream.read(buffer)) != -1) {
            total += read;
            DomainRules.require(total <= max, "Expanded transfer exceeds 100 MiB");
            bytes.write(buffer, 0, read);
        }
        return bytes.toByteArray();
    }

    private Path temporary() {
        try {
            return Files.createTempFile("project-finance-transfer-", ".sqlite");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot allocate transfer staging file", e);
        }
    }

    private void remove(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot remove transfer staging file", e);
        }
    }
}
