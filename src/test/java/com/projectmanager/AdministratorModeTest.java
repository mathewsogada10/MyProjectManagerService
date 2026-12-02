package com.projectmanager;

import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.services.AccountRecoveryService;
import com.projectmanager.services.LedgerService;
import com.projectmanager.utilities.OwnerPasswordResetCommand;
import java.io.Console;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdministratorModeTest {
    @Test
    void maintenanceContextResetsExistingOwnerWithoutAnHttpServer() {
        try (var context = new SpringApplicationBuilder(ProjectFinanceApplication.class).web(WebApplicationType.NONE)
                .run("--spring.datasource.url=jdbc:h2:mem:maintenance-test", "--spring.main.banner-mode=off")) {
            var recovery = context.getBean(AccountRecoveryService.class);
            var ledger = context.getBean(LedgerService.class);
            recovery.setup(new LedgerService.Setup("maintenance-owner", "test-only-original-password", "Maintenance test", "KES", "UTC"));
            var before = ledger.snapshot();
            Console console = mock(Console.class);
            when(console.readLine("Type RESET to replace the owner password and revoke all recovery codes: ")).thenReturn("RESET");
            when(console.readPassword("New password: ")).thenReturn("test-only-new-password".toCharArray());
            when(console.readPassword("Confirm new password: ")).thenReturn("test-only-new-password".toCharArray());
            context.getBean(OwnerPasswordResetCommand.class).run(console);
            String hash = context.getBean(FinancialRepository.class).passwordHash("maintenance-owner").orElseThrow();
            assertThat(context.getBean(PasswordEncoder.class).matches("test-only-new-password", hash)).isTrue();
            assertThat(recovery.remaining("maintenance-owner")).isZero();
            assertThat(ledger.snapshot()).isEqualTo(before);
        }
    }
}
