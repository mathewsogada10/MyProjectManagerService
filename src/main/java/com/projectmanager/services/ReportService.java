package com.projectmanager.services;

import com.projectmanager.models.FinancialReport;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.ReportFilter;
import com.projectmanager.models.Snapshot;
import com.projectmanager.utilities.DomainRules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class ReportService {
    private final Clock clock;

    public ReportService(Clock clock) {
        this.clock = clock;
    }

    public static boolean matchesStatus(Project p, String status, LocalDate today) {
        boolean planned = today.isBefore(p.startDate());
        boolean ended = p.endDate() != null && today.isAfter(p.endDate());
        return switch (status) {
            case "PLANNED" -> planned;
            case "ENDED" -> ended;
            case "ACTIVE" -> !planned && !ended;
            case "ONGOING" -> !planned && !ended && p.endDate() == null;
            default -> true;
        };
    }

    public FinancialReport report(Snapshot state, ReportFilter filter) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(state.workspace().timezone())));
        Map<String, Project> projects = new HashMap<>();
        state.projects().stream().filter(p -> p.deletedAt() == null).forEach(p -> projects.put(p.recordId(), p));
        String search = filter.search().toLowerCase(Locale.ROOT);
        List<FinancialTransaction> records = state.transactions().stream().filter(t -> t.deletedAt() == null)
                .filter(t -> projects.containsKey(t.projectId()))
                .filter(t -> filter.from() == null || !t.transactionDate().isBefore(filter.from()))
                .filter(t -> filter.to() == null || !t.transactionDate().isAfter(filter.to()))
                .filter(t -> filter.projectIds().isEmpty() || filter.projectIds().contains(t.projectId()))
                .filter(t -> matchesStatus(projects.get(t.projectId()), filter.status(), today))
                .filter(t -> "ALL".equals(filter.archive()) || ("ARCHIVED".equals(filter.archive()) == (projects.get(t.projectId()).archivedAt() != null)))
                .filter(t -> filter.categoryId().isBlank() || filter.categoryId().equals(t.categoryId()))
                .filter(t -> "ALL".equals(filter.type()) || filter.type().equals(t.type()))
                .filter(t -> (t.title() + " " + java.util.Objects.toString(t.notes(), "") + " "
                        + java.util.Objects.toString(t.reference(), "")).toLowerCase(Locale.ROOT).contains(search))
                .sorted(Comparator.comparing(FinancialTransaction::transactionDate).reversed().thenComparing(FinancialTransaction::recordId)).toList();
        LocalDate first = filter.from() == null ? records.stream().map(FinancialTransaction::transactionDate).min(LocalDate::compareTo).orElse(today) : filter.from();
        LocalDate last = filter.to() == null ? records.stream().map(FinancialTransaction::transactionDate).max(LocalDate::compareTo).orElse(today) : filter.to();
        if (last.isBefore(first)) {
            if (filter.from() == null) {
                first = last.withDayOfMonth(1);
            } else {
                last = first;
            }
        }
        YearMonth start = YearMonth.from(first);
        YearMonth end = YearMonth.from(last);
        DomainRules.require(ChronoUnit.MONTHS.between(start, end) < 1200, "Chart periods must not exceed 1200 months");
        Map<YearMonth, BigDecimal[]> groups = new HashMap<>();
        BigDecimal revenue = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        for (FinancialTransaction record : records) {
            BigDecimal amount = new BigDecimal(record.amount());
            boolean isRevenue = "REVENUE".equals(record.type());
            if (isRevenue) {
                revenue = revenue.add(amount);
            } else {
                expenses = expenses.add(amount);
            }
            BigDecimal[] group = groups.computeIfAbsent(YearMonth.from(record.transactionDate()), key -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            group[isRevenue ? 0 : 1] = group[isRevenue ? 0 : 1].add(amount);
        }
        int scale = DomainRules.scale(state.workspace().currency());
        List<FinancialReport.Month> months = new ArrayList<>();
        for (YearMonth month = start; !month.isAfter(end); month = month.plusMonths(1)) {
            BigDecimal[] group = groups.getOrDefault(month, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            months.add(new FinancialReport.Month(month.toString(), format(group[0], scale), format(group[1], scale), format(group[0].subtract(group[1]), scale)));
        }
        return new FinancialReport(records, records.size(), format(revenue, scale), format(expenses, scale),
                format(revenue.subtract(expenses), scale), months);
    }

    private String format(BigDecimal value, int scale) {
        return value.setScale(scale, RoundingMode.UNNECESSARY).toPlainString();
    }
}
