package com.projectmanager.controllers;

import com.projectmanager.repositories.FinancialRepository;
import com.projectmanager.services.LedgerService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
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
    private final LedgerService service;
    private final PasswordEncoder passwords;

    public AuthenticationController(FinancialRepository repository, LedgerService service, PasswordEncoder passwords) {
        this.repository = repository;
        this.service = service;
        this.passwords = passwords;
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
    public void setup(@RequestBody LedgerService.Setup body) {
        service.setup(body, passwords);
    }
}
