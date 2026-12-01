package com.projectmanager.models;

import java.time.Instant;
import java.time.LocalDate;

public record FinancialTransaction(String recordId, long revision, Instant createdAt, Instant updatedAt,
        Instant deletedAt, String projectId, String type, LocalDate transactionDate, String title,
        String categoryId, String amount, String currency, String reference, String notes,
        String quantity, String unit, String unitRate) implements DomainRecord { }
