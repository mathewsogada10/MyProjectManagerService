package com.projectmanager.models;

import java.time.Instant;

public sealed interface DomainRecord permits Project, Category, FinancialTransaction {
    String recordId();
    long revision();
    Instant createdAt();
    Instant updatedAt();
    Instant deletedAt();
}
