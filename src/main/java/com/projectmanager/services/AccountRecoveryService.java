package com.projectmanager.services;

import com.projectmanager.repositories.AccountRecoveryRepository;
import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.PasswordRules;
import com.projectmanager.utilities.RecoveryCodes;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccountRecoveryService {
    private final FinancialRepository owners;
    private final AccountRecoveryRepository recovery;
    private final LedgerService ledger;
    private final PasswordEncoder passwords;
    private final TransactionTemplate transactions;
    private final SessionRegistry sessions;
    private final Clock clock;

    public AccountRecoveryService(FinancialRepository owners, AccountRecoveryRepository recovery, LedgerService ledger,
            PasswordEncoder passwords, TransactionTemplate transactions, SessionRegistry sessions, Clock clock) {
        this.owners = owners;
        this.recovery = recovery;
        this.ledger = ledger;
        this.passwords = passwords;
        this.transactions = transactions;
        this.sessions = sessions;
        this.clock = clock;
    }

    public record CodeSet(String username, List<String> codes) { }
    public record Recovery(String username, String recoveryCode, String newPassword) { }

    public synchronized CodeSet setup(LedgerService.Setup input) {
        return transactions.execute(status -> {
            ledger.setup(input, passwords);
            return replaceCodes(input.username());
        });
    }

    public synchronized int remaining(String username) {
        return recovery.count(username);
    }

    public synchronized CodeSet generate(String username, String currentPassword) {
        String hash = owners.passwordHash(username).orElseThrow(() -> new DomainException("Owner account not found"));
        if (currentPassword == null || currentPassword.length() > 72
                || currentPassword.getBytes(StandardCharsets.UTF_8).length > 72 || !passwords.matches(currentPassword, hash)) {
            throw new DomainException("Current password is incorrect; recovery codes were not changed");
        }
        return transactions.execute(status -> replaceCodes(username));
    }

    private CodeSet replaceCodes(String username) {
        List<String> codes = IntStream.range(0, 8).mapToObj(index -> RecoveryCodes.generate()).toList();
        recovery.replace(username, codes.stream().map(RecoveryCodes::hash).toList());
        recovery.attempts(0, 0);
        return new CodeSet(username, codes);
    }

    public synchronized void recover(Recovery input) {
        PasswordRules.validate(input.newPassword());
        HttpStatus failure = transactions.execute(status -> {
            var attempts = recovery.attempts();
            long now = clock.millis();
            if (attempts.lockedUntil() > now) {
                return HttpStatus.TOO_MANY_REQUESTS;
            }
            int failures = attempts.lockedUntil() == 0 ? attempts.failures() : 0;
            String username = Objects.toString(input.username(), "");
            String codeHash = RecoveryCodes.hash(input.recoveryCode());
            if (username.length() > 100 || codeHash.isEmpty() || !recovery.consume(username, codeHash)) {
                int count = failures + 1;
                recovery.attempts(count, count >= 5 ? now + Duration.ofMinutes(15).toMillis() : 0);
                return HttpStatus.BAD_REQUEST;
            }
            owners.updatePassword(username, passwords.encode(input.newPassword()));
            recovery.attempts(0, 0);
            return null;
        });
        // Failed attempts must commit; throwing inside the transaction would undo the throttle.
        if (failure != null) {
            throw new DomainException(failure, failure == HttpStatus.TOO_MANY_REQUESTS
                    ? "Too many recovery attempts. Wait 15 minutes or use the administrator reset command."
                    : "Recovery failed. Check the username and recovery code, or contact the server administrator.");
        }
        expireSessions(input.username());
    }

    public synchronized void administratorReset(String newPassword) {
        PasswordRules.validate(newPassword);
        String username = owners.ownerUsername().orElseThrow(() -> new DomainException("No owner exists; use initial setup instead"));
        transactions.executeWithoutResult(status -> {
            owners.updatePassword(username, passwords.encode(newPassword));
            recovery.replace(username, List.of());
            recovery.attempts(0, 0);
        });
        expireSessions(username);
    }

    private void expireSessions(String username) {
        for (Object principal : sessions.getAllPrincipals()) {
            if (principal instanceof UserDetails user && user.getUsername().equals(username)) {
                sessions.getAllSessions(principal, false).forEach(session -> session.expireNow());
            }
        }
    }
}
