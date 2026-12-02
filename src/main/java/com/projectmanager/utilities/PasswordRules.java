package com.projectmanager.utilities;

import java.nio.charset.StandardCharsets;

public final class PasswordRules {
    private PasswordRules() { }

    public static void validate(String password) {
        DomainRules.require(password != null && password.length() >= 12 && password.length() <= 72
                && password.getBytes(StandardCharsets.UTF_8).length <= 72,
                "Password must be at least 12 characters and at most 72 UTF-8 bytes");
    }
}
