package com.projectmanager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lowagie.text.pdf.PdfReader;
import com.projectmanager.models.Category;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.FinancialReport;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.ReportFilter;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.services.ExportService;
import com.projectmanager.services.LedgerService;
import com.projectmanager.services.ReportService;
import com.projectmanager.services.TransferCodec;
import com.projectmanager.services.TransferService;
import com.projectmanager.utilities.DomainException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:finance-test;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class FinancialApplicationTest {
    @TestConfiguration
    static class FixedTime {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired LedgerService ledger;
    @Autowired ReportService reports;
    @Autowired TransferCodec codec;
    @Autowired TransferService transfers;
    @Autowired ExportService exports;
    @Autowired FinancialRepository repository;
    @Autowired ObjectMapper mapper;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM financial_records");
        jdbc.update("DELETE FROM workspace");
        jdbc.update("DELETE FROM app_owner");
        ledger.setup(new LedgerService.Setup("testowner", "test-only-password-123", "Test farm", "KES", "Africa/Nairobi"), passwords);
    }

    private Project project(String type) {
        ObjectNode node = mapper.createObjectNode().put("title", "Project " + type).put("description", "Test, with \"quotes\"\nand a newline")
                .put("projectType", type).put("startDate", "2026-01-01");
        if ("TRANSPORT".equals(type)) {
            node.put("transportRecordingBasis", "GROSS_FARES");
        }
        return (Project) ledger.save(EntityKind.projects, null, node);
    }

    private Category category(String type) {
        return ledger.snapshot().categories().stream().filter(c -> c.entryType().equals(type)).findFirst().orElseThrow();
    }

    private ObjectNode entry(Project project, String type, String amount, String date) {
        return mapper.createObjectNode().put("projectId", project.recordId()).put("type", type)
                .put("categoryId", category(type).recordId()).put("transactionDate", date)
                .put("title", "=SUM(A1:A2), quoted \"record\"").put("notes", "Line one\nLine two")
                .put("amount", amount).put("currency", "KES");
    }

    private FinancialReport report(Map<String, String> filter) {
        return reports.report(ledger.snapshot(), ReportFilter.parse(filter));
    }

    @Test
    void monthlyTotalsIncludeZeroMonthsAndLossesAndRespectAllMatchingRows() {
        Project p = project("CROP");
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10000", "2026-01-15"));
        ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "7000", "2026-01-15"));
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "4000", "2026-03-10"));
        ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "5000", "2026-03-10"));
        FinancialReport r = report(Map.of("from", "2026-01-15", "to", "2026-03-10"));
        assertThat(r.count()).isEqualTo(4);
        assertThat(List.of(r.revenue(), r.expenses(), r.netProfit())).containsExactly("14000.00", "12000.00", "2000.00");
        assertThat(r.months()).extracting(FinancialReport.Month::netProfit).containsExactly("3000.00", "0.00", "-1000.00");
        assertThat(report(Map.of("search", "missing")).count()).isZero();
        assertThat(report(Map.of("search", "null")).count()).isZero();
        assertThat(report(Map.of("to", "2025-12-31")).months()).extracting(FinancialReport.Month::month).containsExactly("2025-12");
    }

    @Test
    void equipmentRateIsExactAndFutureAndInvalidAmountsAreRejected() {
        Project p = project("EQUIPMENT_SERVICES");
        ObjectNode body = entry(p, "REVENUE", "0.01", "2026-02-01").put("quantity", "0.125").put("unit", "ACRE").put("unitRate", "0.04");
        ledger.save(EntityKind.transactions, null, body);
        assertThat(report(Map.of()).revenue()).isEqualTo("0.01");
        assertThatThrownBy(() -> ledger.save(EntityKind.transactions, null, body.deepCopy().put("amount", "0.02")))
                .isInstanceOf(DomainException.class).hasMessageContaining("quantity x rate");
        for (String value : List.of("0", "-1", "1.001", "NaN", "1e2")) {
            assertThatThrownBy(() -> ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", value, "2026-02-01"))).isInstanceOf(DomainException.class);
        }
        assertThatThrownBy(() -> ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "1", "2026-12-01")))
                .isInstanceOf(DomainException.class).hasMessageContaining("today");
    }

    @Test
    void statusArchiveAndPeriodConfirmationsAreConsistent() {
        Project p = project("EQUIPMENT_SERVICES");
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10000", "2026-01-01"));
        assertThat(report(Map.of("status", "ONGOING")).count()).isEqualTo(1);
        assertThat(report(Map.of("status", "PLANNED")).count()).isZero();
        ObjectNode update = mapper.valueToTree(p);
        update.put("archivedAt", "2026-11-30T12:00:00Z");
        ledger.save(EntityKind.projects, p.recordId(), update);
        assertThat(report(Map.of("archive", "ALL")).revenue()).isEqualTo("10000.00");
        assertThat(report(Map.of("archive", "UNARCHIVED")).count()).isZero();
        assertThatThrownBy(() -> ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "10", "2026-02-01")))
                .isInstanceOf(DomainException.class).hasMessageContaining("Restore");
        Project crop = project("CROP");
        ObjectNode late = entry(crop, "EXPENSE", "50", "2025-12-31");
        assertThatThrownBy(() -> ledger.save(EntityKind.transactions, null, late)).hasMessageContaining("outside");
        ledger.save(EntityKind.transactions, null, late.put("confirmOutsidePeriod", true));
        assertThat(report(Map.of("from", "2025-12-31", "to", "2025-12-31")).expenses()).isEqualTo("50.00");
    }

    @Test
    void updatesRejectStaleRevisionsAndCurrencyStaysLockedAfterDeletion() {
        Project p = project("LIVESTOCK");
        FinancialTransaction t = (FinancialTransaction) ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10", "2026-01-01"));
        ObjectNode update = mapper.valueToTree(t);
        update.put("amount", "20");
        ledger.save(EntityKind.transactions, t.recordId(), update);
        assertThatThrownBy(() -> ledger.save(EntityKind.transactions, t.recordId(), update)).hasMessageContaining("changed");
        ledger.delete(EntityKind.transactions, t.recordId(), 2);
        assertThat(report(Map.of()).count()).isZero();
        assertThatThrownBy(() -> ledger.updateWorkspace(new Workspace(null, "Changed", "USD", "UTC"))).hasMessageContaining("Currency cannot change");
        assertThatThrownBy(() -> ledger.delete(EntityKind.projects, p.recordId(), p.revision())).hasMessageContaining("archive");
    }

    @Test
    void bothPortableFormatsRoundTripEveryFieldAndRepeatImportIsNoOp() {
        Project p = project("EQUIPMENT_SERVICES");
        FinancialTransaction deleted = (FinancialTransaction) ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "3.25", "2026-02-01"));
        ledger.delete(EntityKind.transactions, deleted.recordId(), 1);
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10000.00", "2026-02-01").put("quantity", "5").put("unit", "ACRE").put("unitRate", "2000.00"));
        Snapshot state = ledger.snapshot();
        for (String format : List.of("csv", "sqlite")) {
            byte[] bytes = codec.encode(state, format);
            assertThat(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(codec.decode(bytes))).isEqualTo(mapper.valueToTree(state));
            TransferService.Preview preview = transfers.preview(bytes);
            assertThat(preview.counts().get("conflict")).isZero();
            assertThat(preview.counts().get("deleted")).isZero();
            TransferService.ImportResult result = transfers.importData(bytes, Map.of(), false);
            assertThat(result.created() + result.updated() + result.deleted()).isZero();
            assertThat(result.unchanged()).isEqualTo(state.records().size());
        }

    }

    @Test
    void publishCrossPlatformContractFixtures() throws Exception {
        Project p = project("EQUIPMENT_SERVICES");
        ObjectNode revenue = entry(p, "REVENUE", "10250.00", "2026-02-01")
                .put("quantity", "5.125").put("unit", "ACRE").put("unitRate", "2000.00")
                .put("notes", "Unicode: \u7a3b\u7530; commas, quotes \"yes\"\nand newlines");
        ledger.save(EntityKind.transactions, null, revenue);
        FinancialTransaction deleted = (FinancialTransaction) ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "20.00", "2026-02-01"));
        ledger.delete(EntityKind.transactions, deleted.recordId(), 1);
        java.nio.file.Path directory = java.nio.file.Path.of("target", "interchange");
        java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.write(directory.resolve("backend.csv.zip"), transfers.export("csv"));
        java.nio.file.Files.write(directory.resolve("backend.sqlite"), transfers.export("sqlite"));
    }

    @Test
    void deletingAndRestoringRequireExplicitConflictChoices() {
        Project p = project("CROP");
        FinancialTransaction t = (FinancialTransaction) ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10", "2026-02-01"));
        byte[] old = transfers.export("csv");
        ledger.delete(EntityKind.transactions, t.recordId(), 1);
        assertThatThrownBy(() -> transfers.importData(old, Map.of(), false)).hasMessageContaining("Choose Keep");
        transfers.importData(old, Map.of("transactions:" + t.recordId(), "KEEP"), false);
        assertThat(report(Map.of()).count()).isZero();
        transfers.importData(old, Map.of("transactions:" + t.recordId(), "INCOMING"), false);
        assertThat(report(Map.of()).revenue()).isEqualTo("10.00");
    }

    @Test
    void adoptionRequiresEmptyWorkspaceAndImportRollsBackInvalidMixedChoices() {
        Project crop = project("CROP");
        Snapshot before = ledger.snapshot();
        Project equipment = new Project(crop.recordId(), crop.revision() + 1, crop.createdAt(), crop.updatedAt(), null,
                "EQUIPMENT_SERVICES", crop.title(), crop.description(), null, crop.startDate(), null, null, null);
        FinancialTransaction service = new FinancialTransaction(UUID.randomUUID().toString(), 1, crop.createdAt(), crop.updatedAt(), null,
                crop.recordId(), "REVENUE", LocalDate.parse("2026-02-01"), "Tilling", category("REVENUE").recordId(), "10.00", "KES", null, null, "1", "ACRE", "10.00");
        Snapshot incoming = new Snapshot(before.workspace(), List.of(equipment), before.categories(), List.of(service));
        byte[] bytes = codec.encode(incoming, "csv");
        assertThatThrownBy(() -> transfers.importData(bytes, Map.of("projects:" + crop.recordId(), "KEEP"), false)).hasMessageContaining("equipment revenue");
        assertThat(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(ledger.snapshot())).isEqualTo(mapper.valueToTree(before));
        Snapshot foreign = new Snapshot(new Workspace(UUID.randomUUID().toString(), "Other", "KES", "Africa/Nairobi"),
                incoming.projects(), incoming.categories(), incoming.transactions());
        assertThatThrownBy(() -> transfers.importData(codec.encode(foreign, "sqlite"), Map.of(), true)).hasMessageContaining("Different workspace");
        jdbc.update("DELETE FROM financial_records");
        transfers.importData(codec.encode(foreign, "sqlite"), Map.of(), true);
        assertThat(ledger.snapshot().workspace()).isEqualTo(foreign.workspace());
        assertThat(report(Map.of()).revenue()).isEqualTo("10.00");
    }

    @Test
    void malformedAndUnsafeTransfersAreRejectedWithoutChanges() throws Exception {
        Snapshot before = ledger.snapshot();
        assertThatThrownBy(() -> codec.decode("not a database".getBytes(StandardCharsets.UTF_8))).hasMessageContaining("canonical");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("../bad.csv"));
            zip.write('x');
        }
        assertThatThrownBy(() -> transfers.preview(bytes.toByteArray())).hasMessageContaining("unsafe");
        assertThat(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(ledger.snapshot())).isEqualTo(mapper.valueToTree(before));
    }

    @Test
    void olderSameWorkspaceTransferPreservesCurrentWorkspaceSettings() {
        project("CROP");
        Snapshot current = ledger.snapshot();
        Workspace olderSettings = new Workspace(current.workspace().workspaceId(), "Older name", "KES", "Pacific/Auckland");
        Snapshot old = new Snapshot(olderSettings, current.projects(), current.categories(), current.transactions());
        byte[] file = codec.encode(old, "csv");
        assertThat(transfers.preview(file).workspaceConflict()).isFalse();
        transfers.importData(file, Map.of(), false);
        assertThat(ledger.snapshot().workspace()).isEqualTo(current.workspace());
    }

    @Test
    void exportsAreValidFilesContainAllRowsAndNeverEvaluateFreeText() throws Exception {
        Project p = project("EQUIPMENT_SERVICES");
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10000", "2026-01-01").put("quantity", "5").put("unit", "ACRE").put("unitRate", "2000"));
        ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "6500", "2026-01-01"));
        byte[] xlsx = exports.excel(ledger.snapshot(), Map.of());
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(3);
            assertThat(workbook.getSheet("Revenue").getRow(1).getCell(4).getCellType()).isEqualTo(CellType.STRING);
            assertThat(workbook.getSheet("Revenue").getRow(1).getCell(10).getStringCellValue()).isEqualTo("5");
            assertThat(workbook.getSheet("Expenses").getRow(2).getCell(6).getNumericCellValue()).isEqualTo(6500);
        }
        byte[] pdf = exports.pdf(ledger.snapshot(), Map.of(), Set.of("netProfit"));
        PdfReader reader = new PdfReader(pdf);
        assertThat(reader.getNumberOfPages()).isPositive();
        reader.close();
        assertThatThrownBy(() -> exports.pdf(ledger.snapshot(), Map.of(), Set.of())).hasMessageContaining("Select");
    }

    @Test
    void pdfPlotsEachSelectedSeriesAsAMonthlyLineAcrossZeroMonthsAndLosses() throws Exception {
        Project p = project("CROP");
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10000", "2026-01-15"));
        ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "7000", "2026-01-15"));
        ledger.save(EntityKind.transactions, null, entry(p, "EXPENSE", "1000", "2026-03-10"));
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "500", "2026-04-01"));
        Pattern threeMonthLine = Pattern.compile("(?m)^[-.\\d]+ [-.\\d]+ m\\R[-.\\d]+ [-.\\d]+ l\\R[-.\\d]+ [-.\\d]+ l\\RS$");
        for (Set<String> visible : List.of(Set.of("revenue", "expenses", "netProfit"), Set.of("revenue", "expenses"))) {
            byte[] pdf = exports.pdf(ledger.snapshot(), Map.of("from", "2026-01-15", "to", "2026-03-10"), visible);
            PdfReader reader = new PdfReader(pdf);
            try {
                String drawing = new String(reader.getPageContent(1), StandardCharsets.ISO_8859_1);
                assertThat(threeMonthLine.matcher(drawing).results().count()).isEqualTo(visible.size());
            } finally {
                reader.close();
            }
        }
    }

    @Test
    void previewAllowsKeepingDeletedIncomingParentWhenDestinationHasExtraReceipts() {
        Project p = project("CROP");
        ledger.save(EntityKind.transactions, null, entry(p, "REVENUE", "10", "2026-02-01"));
        Snapshot current = ledger.snapshot();
        Project incomingDeletion = new Project(p.recordId(), 2, p.createdAt(), p.updatedAt(), p.updatedAt(),
                p.projectType(), p.title(), p.description(), p.reference(), p.startDate(), p.endDate(), p.archivedAt(), p.transportRecordingBasis());
        byte[] file = codec.encode(new Snapshot(current.workspace(), List.of(incomingDeletion), current.categories(), List.of()), "csv");
        TransferService.Preview preview = transfers.preview(file);
        assertThat(preview.projected()).isNull();
        assertThat(preview.projectedWarning()).contains("Resolve conflicts");
        assertThat(preview.rows()).anySatisfy(row -> {
            assertThat(row.recordId()).isEqualTo(p.recordId());
            assertThat(row.action()).isEqualTo("DELETE");
        });
        assertThatThrownBy(() -> transfers.importData(file, Map.of("projects:" + p.recordId(), "INCOMING"), false))
                .hasMessageContaining("deleted record");
        transfers.importData(file, Map.of("projects:" + p.recordId(), "KEEP"), false);
        assertThat(report(Map.of()).revenue()).isEqualTo("10.00");
    }

    @Test
    void setupRejectsWhitespaceUsernameBeforePersistingAnyOwner() {
        jdbc.update("DELETE FROM financial_records");
        jdbc.update("DELETE FROM workspace");
        jdbc.update("DELETE FROM app_owner");
        assertThatThrownBy(() -> ledger.setup(new LedgerService.Setup(" owner ", "test-only-password-123", "Test", "USD", "UTC"), passwords))
                .hasMessageContaining("whitespace");
        assertThat(repository.hasOwner()).isFalse();
        assertThat(repository.workspace()).isEmpty();
    }

    @Test
    void authenticationAndCsrfProtectEveryFinancialApi() throws Exception {
        mvc.perform(get("/api/data")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/session")).andExpect(status().isOk());
        mvc.perform(post("/api/projects").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "testowner").param("password", "wrong"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "testowner").param("password", "test-only-password-123"))
                .andExpect(status().isNoContent());
    }

    @Test
    @WithMockUser
    void malformedDomainInputIsAnExplicitClientError() throws Exception {
        mvc.perform(post("/api/projects").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Missing type\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/report").param("from", "2026-03-01").param("to", "2026-01-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
    }
}
