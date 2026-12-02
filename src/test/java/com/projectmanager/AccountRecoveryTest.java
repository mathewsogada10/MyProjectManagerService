package com.projectmanager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.Project;
import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.services.AccountRecoveryService;
import com.projectmanager.services.LedgerService;
import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.OwnerPasswordResetCommand;
import java.io.Console;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recovery-test;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AccountRecoveryTest {
    private static final String USERNAME = "recovery-owner";
    private static final String PASSWORD = "test-only-original-password";
    private static final String NEW_PASSWORD = "test-only-replacement-password";

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-30T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }

    @TestConfiguration
    static class TestTime {
        @Bean @Primary MutableClock recoveryClock() { return new MutableClock(); }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountRecoveryService recovery;
    @Autowired FinancialRepository owners;
    @Autowired LedgerService ledger;
    @Autowired PasswordEncoder passwords;
    @Autowired OwnerPasswordResetCommand command;
    @Autowired MutableClock clock;
    AccountRecoveryService.CodeSet codes;

    private LedgerService.Setup setup() {
        return new LedgerService.Setup(USERNAME, PASSWORD, "Recovery test farm", "KES", "Africa/Nairobi");
    }

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM financial_records");
        jdbc.update("DELETE FROM workspace");
        jdbc.update("DELETE FROM app_owner");
        jdbc.update("DELETE FROM recovery_attempts");
        clock.now = Instant.parse("2026-11-30T12:00:00Z");
        codes = recovery.setup(setup());
    }

    private MockHttpSession login(String password) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf())
                .param("username", USERNAME).param("password", password)).andExpect(status().isNoContent())
                .andReturn().getRequest().getSession(false);
    }

    private String payload(String username, String code, String password) throws Exception {
        return mapper.writeValueAsString(new AccountRecoveryService.Recovery(username, code, password));
    }

    private AccountRecoveryService.Recovery request(String code) {
        return new AccountRecoveryService.Recovery(USERNAME, code, NEW_PASSWORD);
    }

    private JsonNode codeResponse() throws Exception {
        return mapper.readTree(mvc.perform(post("/api/auth/recovery-codes").with(user(USERNAME)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("currentPassword", PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String financialState() throws Exception {
        Project project = (Project) ledger.save(EntityKind.projects, null, mapper.createObjectNode()
                .put("title", "Rice season").put("description", "Keep this project").put("projectType", "CROP").put("startDate", "2026-01-01"));
        String category = ledger.snapshot().categories().stream().filter(c -> c.entryType().equals("REVENUE")).findFirst().orElseThrow().recordId();
        ledger.save(EntityKind.transactions, null, mapper.createObjectNode().put("projectId", project.recordId())
                .put("type", "REVENUE").put("categoryId", category).put("transactionDate", "2026-02-01")
                .put("title", "Rice sold").put("amount", "45000.00").put("currency", "KES"));
        return mapper.writeValueAsString(ledger.snapshot());
    }

    @Test
    void setupReturnsCodesOnceAndStoresOnlyHashes() throws Exception {
        jdbc.update("DELETE FROM financial_records");
        jdbc.update("DELETE FROM workspace");
        jdbc.update("DELETE FROM app_owner");
        String result = mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(setup()))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode response = mapper.readTree(result);
        assertThat(response.path("username").asText()).isEqualTo(USERNAME);
        List<String> issued = mapper.convertValue(response.path("codes"), mapper.getTypeFactory().constructCollectionType(List.class, String.class));
        assertThat(issued).hasSize(8).doesNotHaveDuplicates();
        List<String> hashes = jdbc.queryForList("SELECT code_hash FROM owner_recovery_codes", String.class);
        assertThat(hashes).hasSize(8).doesNotContainAnyElementsOf(issued);
        assertThat(hashes).allMatch(hash -> hash.matches("[a-f0-9]{64}"));
        String statusBody = mvc.perform(get("/api/auth/recovery-codes").with(user(USERNAME)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(statusBody).isEqualTo("{\"remainingCodes\":8}");
        mvc.perform(get("/api/data")).andExpect(status().isUnauthorized());
        recovery.recover(request(issued.getFirst()));
        assertThat(passwords.matches(NEW_PASSWORD, owners.passwordHash(USERNAME).orElseThrow())).isTrue();
    }

    @Test
    void legacyOwnersCanEnrollAndRotationRequiresCurrentPassword() throws Exception {
        jdbc.update("DELETE FROM owner_recovery_codes");
        assertThat(recovery.remaining(USERNAME)).isZero();
        String before = financialState();
        mvc.perform(post("/api/auth/recovery-codes").with(user(USERNAME)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"incorrect-password\"}")).andExpect(status().isBadRequest());
        assertThat(recovery.remaining(USERNAME)).isZero();
        JsonNode first = codeResponse();
        JsonNode second = codeResponse();
        assertThatThrownBy(() -> recovery.recover(request(first.path("codes").get(0).asText())))
                .isInstanceOf(DomainException.class).hasMessageContaining("Recovery failed");
        recovery.recover(request(second.path("codes").get(0).asText()));
        assertThat(recovery.remaining(USERNAME)).isEqualTo(7);
        assertThat(mapper.writeValueAsString(ledger.snapshot())).isEqualTo(before);
    }

    @Test
    void resetConsumesOneCodePreservesDataAndExpiresEveryExistingSession() throws Exception {
        String before = financialState();
        MockHttpSession first = login(PASSWORD);
        MockHttpSession second = login(PASSWORD);
        String normalized = codes.codes().getFirst().replace("-", " ").toLowerCase(java.util.Locale.ROOT);
        var result = mvc.perform(post("/api/auth/recover").session(first).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(payload(USERNAME, normalized, NEW_PASSWORD))).andExpect(status().isNoContent()).andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
        mvc.perform(get("/api/data").session(second)).andExpect(status().isUnauthorized());
        assertThat(first.isInvalid()).isTrue();
        assertThat(recovery.remaining(USERNAME)).isEqualTo(7);
        mvc.perform(post("/api/auth/recover").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(payload(USERNAME, codes.codes().getFirst(), NEW_PASSWORD))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", USERNAME).param("password", PASSWORD))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/data").session(login(NEW_PASSWORD))).andExpect(status().isOk());
        assertThat(mapper.writeValueAsString(ledger.snapshot())).isEqualTo(before);
    }

    @Test
    void invalidCodesAndUnknownUsersSharePersistentThrottleAndUnlockAfterFifteenMinutes() throws Exception {
        String message = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            String result = mvc.perform(post("/api/auth/recover").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(payload(attempt % 2 == 0 ? "unknown-owner" : USERNAME, "not-a-code", NEW_PASSWORD)))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            if (message == null) {
                message = result;
            }
            assertThat(result).isEqualTo(message);
        }
        assertThat(jdbc.queryForObject("SELECT failures FROM recovery_attempts WHERE singleton=1", Integer.class)).isEqualTo(5);
        mvc.perform(post("/api/auth/recover").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(payload(USERNAME, codes.codes().getFirst(), NEW_PASSWORD))).andExpect(status().isTooManyRequests());
        assertThat(recovery.remaining(USERNAME)).isEqualTo(8);
        assertThat(login(PASSWORD)).isNotNull();
        clock.now = clock.now.plus(Duration.ofMinutes(15));
        recovery.recover(request(codes.codes().getFirst()));
        assertThat(recovery.remaining(USERNAME)).isEqualTo(7);
    }

    @Test
    void passwordPolicyFailureDoesNotConsumeCodeOrChangeCredentials() throws Exception {
        String hash = owners.passwordHash(USERNAME).orElseThrow();
        for (String invalid : List.of("too-short", "x".repeat(73), "\u00e9".repeat(37))) {
            mvc.perform(post("/api/auth/recover").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(payload(USERNAME, codes.codes().getFirst(), invalid))).andExpect(status().isBadRequest());
        }
        assertThat(owners.passwordHash(USERNAME)).contains(hash);
        assertThat(recovery.remaining(USERNAME)).isEqualTo(8);
        recovery.recover(request(codes.codes().getFirst()));
    }

    @Test
    void recoveryAndCodeManagementRetainCsrfAndAuthenticationGates() throws Exception {
        mvc.perform(get("/api/auth/recovery-codes")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/recovery-codes").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"ignored\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/recovery-codes").with(user(USERNAME)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"ignored\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/recover").contentType(MediaType.APPLICATION_JSON)
                .content(payload(USERNAME, codes.codes().getFirst(), NEW_PASSWORD))).andExpect(status().isForbidden());
        assertThat(recovery.remaining(USERNAME)).isEqualTo(8);
    }

    @Test
    void concurrentReuseCanOnlyResetPasswordOnce() throws Exception {
        Callable<HttpStatus> attempt = () -> {
            try {
                recovery.recover(request(codes.codes().getFirst()));
                return HttpStatus.NO_CONTENT;
            } catch (DomainException failure) {
                return failure.status();
            }
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = executor.invokeAll(List.of(attempt, attempt));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(HttpStatus.NO_CONTENT, HttpStatus.BAD_REQUEST);
        }
        assertThat(recovery.remaining(USERNAME)).isEqualTo(7);
    }

    @Test
    void administratorCommandChangesOnlyCredentialsAndRevokesCodes() throws Exception {
        String before = financialState();
        MockHttpSession existing = login(PASSWORD);
        Console console = mock(Console.class);
        char[] password = NEW_PASSWORD.toCharArray();
        char[] confirmation = NEW_PASSWORD.toCharArray();
        when(console.readLine("Type RESET to replace the owner password and revoke all recovery codes: ")).thenReturn("RESET");
        when(console.readPassword("New password: ")).thenReturn(password);
        when(console.readPassword("Confirm new password: ")).thenReturn(confirmation);
        command.run(console);
        assertThat(passwords.matches(NEW_PASSWORD, owners.passwordHash(USERNAME).orElseThrow())).isTrue();
        assertThat(password).containsOnly('\0');
        assertThat(confirmation).containsOnly('\0');
        assertThat(recovery.remaining(USERNAME)).isZero();
        assertThat(mapper.writeValueAsString(ledger.snapshot())).isEqualTo(before);
        mvc.perform(get("/api/data").session(existing)).andExpect(status().isUnauthorized());
    }

    @Test
    void cancelledMismatchedAndNoninteractiveAdministratorResetsLeaveCredentialsUntouched() {
        String hash = owners.passwordHash(USERNAME).orElseThrow();
        Console console = mock(Console.class);
        when(console.readLine("Type RESET to replace the owner password and revoke all recovery codes: ")).thenReturn("cancel", "RESET");
        when(console.readPassword("New password: ")).thenReturn(NEW_PASSWORD.toCharArray());
        when(console.readPassword("Confirm new password: ")).thenReturn("different".toCharArray());
        assertThatThrownBy(() -> command.run(console)).hasMessageContaining("cancelled");
        assertThatThrownBy(() -> command.run(console)).hasMessageContaining("do not match");
        assertThatThrownBy(() -> command.run(null)).hasMessageContaining("interactive terminal");
        if (System.console() == null) {
            assertThatThrownBy(() -> ProjectFinanceApplication.main(new String[] {"--reset-owner-password"}))
                    .hasMessageContaining("interactive terminal");
        }
        assertThat(owners.passwordHash(USERNAME)).contains(hash);
        assertThat(recovery.remaining(USERNAME)).isEqualTo(8);
    }
}
