package com.projectmanager.models;

import java.time.Instant;

public record Category(String recordId, long revision, Instant createdAt, Instant updatedAt,
        Instant deletedAt, String name, String entryType, boolean active) implements DomainRecord { }
