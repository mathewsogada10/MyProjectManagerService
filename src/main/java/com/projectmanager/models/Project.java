package com.projectmanager.models;

import java.time.Instant;
import java.time.LocalDate;

public record Project(String recordId, long revision, Instant createdAt, Instant updatedAt,
        Instant deletedAt, String projectType, String title, String description, String reference,
        LocalDate startDate, LocalDate endDate, Instant archivedAt, String transportRecordingBasis)
        implements DomainRecord { }
