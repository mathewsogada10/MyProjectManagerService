package com.projectmanager.utilities;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

public final class RecoveryCodes {
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() { }

    public static String generate() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String value = HexFormat.of().withUpperCase().formatHex(bytes);
        return value.substring(0, 8) + "-" + value.substring(8, 16) + "-" + value.substring(16, 24) + "-" + value.substring(24);
    }

    public static String hash(String code) {
        String normalized = code == null || code.length() > 128 ? "" : code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (!normalized.matches("[0-9A-F]{32}")) {
            return "";
        }
        try {
            // These are random 128-bit tokens, not human-chosen passwords.
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }
}
