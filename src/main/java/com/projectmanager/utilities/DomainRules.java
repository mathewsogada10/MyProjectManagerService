package com.projectmanager.utilities;

import com.projectmanager.models.Category;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DomainRules {
    public static final BigDecimal MAX = new BigDecimal("999999999999999.9999");
    private static final Set<String> TYPES = Set.of("CROP", "TRANSPORT", "LIVESTOCK", "EQUIPMENT_SERVICES");
    private static final Set<String> ENTRY_TYPES = Set.of("REVENUE", "EXPENSE");

    private DomainRules() { }

    public static void require(boolean valid, String message) {
        if (!valid) {
            throw new DomainException(message);
        }
    }

    public static void text(String value, int max, boolean required, String field) {
        require(value != null ? value.length() <= max && (!required || !value.isBlank()) : !required,
                field + " is " + (required ? "required and " : "") + "limited to " + max + " characters");
    }

    public static void uuid(String value, String field) {
        try {
            require(value != null && UUID.fromString(value).toString().equals(value), field + " must be a canonical UUID");
        } catch (IllegalArgumentException e) {
            throw new DomainException(field + " must be a UUID");
        }
    }

    public static int scale(String currency) {
        try {
            int scale = Currency.getInstance(currency).getDefaultFractionDigits();
            require(scale >= 0 && scale <= 4, "Currency must support between zero and four fraction digits");
            return scale;
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new DomainException("A supported ISO currency is required");
        }
    }

    public static void workspace(Workspace w) {
        require(w != null, "Workspace is required");
        uuid(w.workspaceId(), "workspaceId");
        text(w.name(), 200, true, "Workspace name");
        scale(w.currency());
        try {
            ZoneId.of(w.timezone());
        } catch (java.time.DateTimeException | NullPointerException e) {
            throw new DomainException("A valid IANA timezone is required");
        }
    }

    public static BigDecimal positive(String value, int scale, String field) {
        require(value != null && value.length() <= 32 && value.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?"), field + " must be a plain positive decimal string");
        BigDecimal number = new BigDecimal(value);
        require(number.signum() > 0 && number.scale() <= scale && number.compareTo(MAX) <= 0,
                field + " must be positive, within range, with at most " + scale + " decimal places");
        return number;
    }

    public static void validate(Snapshot s, Clock clock) {
        workspace(s.workspace());
        Set<String> keys = new HashSet<>();
        for (DomainRecord r : s.records()) {
            String context = r.getClass().getSimpleName() + " " + r.recordId() + ": ";
            uuid(r.recordId(), context + "recordId");
            require(keys.add(r.getClass().getName() + r.recordId()), context + "duplicate identifier");
            require(r.revision() >= 1 && r.revision() < Long.MAX_VALUE && r.createdAt() != null && r.updatedAt() != null, context + "invalid revision/audit fields");
        }
        Map<String, Project> projects = new HashMap<>();
        for (Project p : s.projects()) {
            projects.put(p.recordId(), p);
            require(p.projectType() != null && TYPES.contains(p.projectType()), p.recordId() + ": invalid project type");
            text(p.title(), 200, true, "Project title");
            text(p.description(), 4000, false, "Description");
            text(p.reference(), 200, false, "Reference");
            require(p.startDate() != null && (p.endDate() == null || !p.endDate().isBefore(p.startDate())),
                    p.recordId() + ": end date must be on/after start date");
            if ("TRANSPORT".equals(p.projectType())) {
                require(Set.of("GROSS_FARES", "OWNER_REMITTANCE").contains(p.transportRecordingBasis() == null ? "" : p.transportRecordingBasis()),
                        p.recordId() + ": choose the transport recording basis");
            } else {
                require(p.transportRecordingBasis() == null, "Only transport projects have a transport recording basis");
            }
        }
        Map<String, Category> categories = new HashMap<>();
        for (Category c : s.categories()) {
            categories.put(c.recordId(), c);
            text(c.name(), 200, true, "Category name");
            require(c.entryType() != null && ENTRY_TYPES.contains(c.entryType()), c.recordId() + ": invalid category type");
        }
        int scale = scale(s.workspace().currency());
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(s.workspace().timezone())));
        for (FinancialTransaction t : s.transactions()) {
            String prefix = "Transaction " + t.recordId() + ": ";
            Project project = projects.get(t.projectId());
            Category category = categories.get(t.categoryId());
            require(project != null && category != null, prefix + "missing project/category reference");
            require(t.deletedAt() != null || (project.deletedAt() == null && category.deletedAt() == null), prefix + "references a deleted record");
            require(t.type() != null && ENTRY_TYPES.contains(t.type()) && t.type().equals(category.entryType()), prefix + "category/type mismatch");
            text(t.title(), 200, true, "Transaction title");
            text(t.notes(), 4000, false, "Notes");
            text(t.reference(), 200, false, "Reference");
            require(t.transactionDate() != null && !t.transactionDate().isAfter(today), prefix + "a receipt/payment date up to today is required");
            require(s.workspace().currency().equals(t.currency()), prefix + "currency mismatch");
            BigDecimal amount = positive(t.amount(), scale, prefix + "amount");
            if (t.quantity() != null || t.unit() != null || t.unitRate() != null) {
                require("EQUIPMENT_SERVICES".equals(project.projectType()) && "REVENUE".equals(t.type()), prefix + "quantity/rate requires equipment revenue");
                require(Set.of("ACRE", "HOUR", "JOB").contains(t.unit() == null ? "" : t.unit()), prefix + "invalid/missing service unit");
                BigDecimal quantity = positive(t.quantity(), 4, prefix + "quantity");
                BigDecimal rate = positive(t.unitRate(), scale, prefix + "unit rate");
                BigDecimal expected = quantity.multiply(rate).setScale(scale, RoundingMode.HALF_UP);
                require(amount.compareTo(expected) == 0, prefix + "amount must equal rounded quantity x rate");
            }
        }
        BigDecimal revenue = s.transactions().stream().filter(t -> t.deletedAt() == null && "REVENUE".equals(t.type()))
                .map(t -> new BigDecimal(t.amount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal expenses = s.transactions().stream().filter(t -> t.deletedAt() == null && "EXPENSE".equals(t.type()))
                .map(t -> new BigDecimal(t.amount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        require(revenue.compareTo(MAX) <= 0 && expenses.compareTo(MAX) <= 0, "Aggregate monetary range exceeded");
    }
}
