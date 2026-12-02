package com.projectmanager.controllers;

import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.services.LedgerService;
import com.projectmanager.services.AccountRecoveryService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class AuthenticationController {
    private final FinancialRepository repository;
    private final AccountRecoveryService recovery;

    public AuthenticationController(FinancialRepository repository, AccountRecoveryService recovery) {
        this.repository = repository;
        this.recovery = recovery;
    }

    @GetMapping("/auth/session")
    public Map<String, Object> session(Authentication auth, CsrfToken csrf) {
        boolean authenticated = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("authenticated", authenticated);
        result.put("setupRequired", !repository.hasOwner());
        result.put("csrfToken", csrf.getToken());
        result.put("csrfHeaderName", csrf.getHeaderName());
        if (authenticated) {
            result.put("username", auth.getName());
        }
        return result;
    }

    @PostMapping("/setup")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountRecoveryService.CodeSet setup(@RequestBody LedgerService.Setup body) {
        return recovery.setup(body);
    }

    public record PasswordConfirmation(String currentPassword) { }

    @GetMapping("/auth/recovery-codes")
    public Map<String, Integer> recoveryStatus(Authentication auth) {
        return Map.of("remainingCodes", recovery.remaining(auth.getName()));
    }

    @PostMapping("/auth/recovery-codes")
    public AccountRecoveryService.CodeSet generateCodes(Authentication auth, @RequestBody PasswordConfirmation body) {
        return recovery.generate(auth.getName(), body.currentPassword());
    }

    @PostMapping("/auth/recover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recover(@RequestBody AccountRecoveryService.Recovery body, HttpServletRequest request) {
        recovery.recover(body);
        var session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }
}
