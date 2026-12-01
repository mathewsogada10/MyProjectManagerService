package com.projectmanager.models;

public enum EntityKind {
    projects(Project.class), categories(Category.class), transactions(FinancialTransaction.class);

    private final Class<? extends DomainRecord> type;

    EntityKind(Class<? extends DomainRecord> type) {
        this.type = type;
    }

    public Class<? extends DomainRecord> type() {
        return type;
    }

    public static EntityKind of(DomainRecord record) {
        return switch (record) {
            case Project ignored -> projects;
            case Category ignored -> categories;
            case FinancialTransaction ignored -> transactions;
        };
    }
}
