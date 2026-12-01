package com.projectmanager.models;

import java.util.ArrayList;
import java.util.List;

public record Snapshot(Workspace workspace, List<Project> projects, List<Category> categories,
        List<FinancialTransaction> transactions) {
    public Snapshot live() {
        return new Snapshot(workspace, projects.stream().filter(p -> p.deletedAt() == null).toList(),
                categories.stream().filter(c -> c.deletedAt() == null).toList(),
                transactions.stream().filter(t -> t.deletedAt() == null).toList());
    }

    public List<DomainRecord> records() {
        List<DomainRecord> result = new ArrayList<>();
        result.addAll(projects);
        result.addAll(categories);
        result.addAll(transactions);
        return result;
    }
}
