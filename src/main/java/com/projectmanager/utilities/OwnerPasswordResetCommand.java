package com.projectmanager.utilities;

import com.projectmanager.services.AccountRecoveryService;
import java.io.Console;
import java.util.Arrays;
import org.springframework.stereotype.Component;

@Component
public class OwnerPasswordResetCommand {
    private final AccountRecoveryService recovery;

    public OwnerPasswordResetCommand(AccountRecoveryService recovery) {
        this.recovery = recovery;
    }

    public void run(Console console) {
        if (console == null) {
            throw new IllegalStateException("Administrator reset requires an interactive terminal; do not pass passwords in arguments or environment variables");
        }
        if (!"RESET".equals(console.readLine("Type RESET to replace the owner password and revoke all recovery codes: "))) {
            throw new IllegalStateException("Administrator reset cancelled; credentials were not changed");
        }
        char[] password = null;
        char[] confirmation = null;
        try {
            password = console.readPassword("New password: ");
            confirmation = console.readPassword("Confirm new password: ");
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) {
                throw new IllegalArgumentException("Passwords do not match; credentials were not changed");
            }
            recovery.administratorReset(new String(password));
            console.printf("Password reset. Financial records are unchanged. Sign in and generate new recovery codes in Settings.%n");
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            if (confirmation != null) {
                Arrays.fill(confirmation, '\0');
            }
        }
    }
}
