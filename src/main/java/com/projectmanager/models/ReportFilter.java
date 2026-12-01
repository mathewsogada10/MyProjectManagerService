package com.projectmanager.models;

import com.projectmanager.utilities.DomainException;
import com.projectmanager.utilities.DomainRules;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record ReportFilter(LocalDate from, LocalDate to, Set<String> projectIds, String status,
        String archive, String categoryId, String search, String type) {
    public static ReportFilter parse(Map<String, String> params) {
        try {
            LocalDate from = date(params.get("from"));
            LocalDate to = date(params.get("to"));
            DomainRules.require(from == null || to == null || !from.isAfter(to), "From date must be on/before To date");
            Set<String> ids = Arrays.stream(params.getOrDefault("projectIds", "").split(","))
                    .filter(s -> !s.isBlank()).collect(Collectors.toSet());
            ids.forEach(id -> DomainRules.uuid(id, "projectIds"));
            String status = params.getOrDefault("status", "ALL");
            String archive = params.getOrDefault("archive", "ALL");
            String type = params.getOrDefault("type", "ALL");
            DomainRules.require(Set.of("ALL", "PLANNED", "ACTIVE", "ONGOING", "ENDED").contains(status), "Unknown project status");
            DomainRules.require(Set.of("ALL", "UNARCHIVED", "ARCHIVED").contains(archive), "Unknown archive filter");
            DomainRules.require(Set.of("ALL", "REVENUE", "EXPENSE").contains(type), "Unknown transaction type");
            String categoryId = params.getOrDefault("categoryId", "");
            if (!categoryId.isBlank()) {
                DomainRules.uuid(categoryId, "categoryId");
            }
            return new ReportFilter(from, to, ids, status, archive, categoryId, params.getOrDefault("search", ""), type);
        } catch (java.time.DateTimeException e) {
            throw new DomainException("Dates must be valid YYYY-MM-DD values");
        }
    }

    private static LocalDate date(String value) {
        return value == null || value.isBlank() ? null : LocalDate.parse(value);
    }
}
