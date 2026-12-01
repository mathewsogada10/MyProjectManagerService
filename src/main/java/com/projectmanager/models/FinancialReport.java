package com.projectmanager.models;

import java.util.List;

public record FinancialReport(List<FinancialTransaction> transactions, long count, String revenue,
        String expenses, String netProfit, List<Month> months) {
    public record Month(String month, String revenue, String expenses, String netProfit) { }
}
