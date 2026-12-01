package com.projectmanager.services;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.projectmanager.models.Category;
import com.projectmanager.models.FinancialReport;
import com.projectmanager.models.FinancialTransaction;
import com.projectmanager.models.Project;
import com.projectmanager.models.ReportFilter;
import com.projectmanager.models.Snapshot;
import com.projectmanager.utilities.DomainRules;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

@Service
public class ExportService {
    private static final com.lowagie.text.pdf.BaseFont CHART_FONT = new Font(Font.HELVETICA).getCalculatedBaseFont(false);
    private final ReportService reports;
    private final Clock clock;

    public ExportService(ReportService reports, Clock clock) {
        this.reports = reports;
        this.clock = clock;
    }

    public byte[] excel(Snapshot state, Map<String, String> parameters) {
        FinancialReport report = reports.report(state, ReportFilter.parse(parameters));
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            CellStyle money = workbook.createCellStyle();
            int scale = DomainRules.scale(state.workspace().currency());
            money.setDataFormat(workbook.createDataFormat().getFormat("#,##0" + (scale == 0 ? "" : "." + "0".repeat(scale))));
            CellStyle date = workbook.createCellStyle();
            date.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
            Sheet summary = workbook.createSheet("Summary");
            int row = 0;
            pair(summary, row++, "Project Finance Manager", "Net profit (recorded cash basis)");
            pair(summary, row++, "Generated (UTC)", clock.instant().toString());
            pair(summary, row++, "Workspace", state.workspace().name());
            pair(summary, row++, "Currency", state.workspace().currency());
            pair(summary, row++, "Timezone", state.workspace().timezone());
            pair(summary, row++, "Filters", parameters.toString());
            pair(summary, row++, "Scope", "All matching rows, regardless of UI pagination; absent dates = lifetime");
            pair(summary, row++, "Records", Long.toString(report.count()));
            amount(summary.createRow(row++), "Total revenue", report.revenue(), money);
            amount(summary.createRow(row++), "Total expenses", report.expenses(), money);
            amount(summary.createRow(row++), "Net profit", report.netProfit(), money);
            pair(summary, row, "Precision", "Amounts over 15 significant digits are exact decimal TEXT, never silently rounded");
            summary.setColumnWidth(0, 28 * 256);
            summary.setColumnWidth(1, 100 * 256);
            Map<String, Project> projects = state.projects().stream().collect(Collectors.toMap(Project::recordId, Function.identity()));
            Map<String, Category> categories = state.categories().stream().collect(Collectors.toMap(Category::recordId, Function.identity()));
            String[] headers = {"recordId", "projectId", "Project", "Date", "Title", "Category", "Amount (numeric or exact text)", "Currency", "Reference", "Notes", "Quantity", "Unit", "Unit rate"};
            for (String type : List.of("REVENUE", "EXPENSE")) {
                Sheet sheet = workbook.createSheet("REVENUE".equals(type) ? "Revenue" : "Expenses");
                Row heading = sheet.createRow(0);
                for (int i = 0; i < headers.length; i++) {
                    heading.createCell(i).setCellValue(headers[i]);
                    sheet.setColumnWidth(i, (i == 0 || i == 1 || i == 9 ? 38 : 24) * 256);
                }
                sheet.createFreezePane(0, 1);
                int n = 1;
                for (FinancialTransaction record : report.transactions()) {
                    if (!record.type().equals(type)) {
                        continue;
                    }
                    Row target = sheet.createRow(n++);
                    String[] text = {record.recordId(), record.projectId(), projects.get(record.projectId()).title(), "", record.title(),
                            categories.get(record.categoryId()).name(), "", record.currency(), record.reference(), record.notes(), record.quantity(), record.unit(), record.unitRate()};
                    for (int i = 0; i < text.length; i++) {
                        target.createCell(i).setCellValue(text[i] == null ? "" : text[i]);
                    }
                    Cell dateCell = target.getCell(3);
                    dateCell.setCellValue(record.transactionDate().atStartOfDay());
                    dateCell.setCellStyle(date);
                    number(target.getCell(6), record.amount(), money);
                    if (record.unitRate() != null) {
                        number(target.getCell(12), record.unitRate(), money);
                    }
                }
                Row total = sheet.createRow(n);
                total.createCell(0).setCellValue("TOTAL (" + (n - 1) + " records)");
                number(total.createCell(6), "REVENUE".equals(type) ? report.revenue() : report.expenses(), money);
            }
            workbook.write(bytes);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Excel export failed", e);
        }
    }

    private void pair(Sheet sheet, int index, String key, String value) {
        Row row = sheet.createRow(index);
        row.createCell(0).setCellValue(key);
        row.createCell(1).setCellValue(value);
    }

    private void amount(Row row, String label, String value, CellStyle style) {
        row.createCell(0).setCellValue(label);
        number(row.createCell(1), value, style);
    }

    private void number(Cell cell, String value, CellStyle style) {
        BigDecimal decimal = new BigDecimal(value);
        if (decimal.stripTrailingZeros().precision() <= 15) {
            cell.setCellValue(decimal.doubleValue());
            cell.setCellStyle(style);
        } else {
            cell.setCellValue(value);
        }
    }

    public byte[] pdf(Snapshot state, Map<String, String> parameters, Set<String> series) {
        DomainRules.require(!series.isEmpty() && Set.of("revenue", "expenses", "netProfit").containsAll(series), "Select at least one valid graph series");
        ReportFilter filter = ReportFilter.parse(parameters);
        FinancialReport report = reports.report(state, filter);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4.rotate(), 36, 36, 36, 36);
        PdfWriter.getInstance(document, bytes);
        document.addTitle("Project Finance Manager - financial trends");
        document.open();
        document.add(new Paragraph("Project Finance Manager", new Font(Font.HELVETICA, 18, Font.BOLD)));
        document.add(new Paragraph(state.workspace().name() + " | " + state.workspace().currency() + " | Generated " + clock.instant(), new Font(Font.HELVETICA, 9)));
        document.add(new Paragraph("Net profit (recorded cash basis). Filters: " + parameters, new Font(Font.HELVETICA, 9)));
        Map<String, String> projectNames = state.projects().stream().collect(Collectors.toMap(Project::recordId, Project::title));
        document.add(new Paragraph("Projects: " + (filter.projectIds().isEmpty() ? "All matching projects" : filter.projectIds().stream().map(id -> projectNames.getOrDefault(id, id)).collect(Collectors.joining(", "))), new Font(Font.HELVETICA, 9)));
        document.add(new Paragraph("Summary (all metrics): Revenue " + report.revenue() + " | Expenses " + report.expenses() + " | Net profit " + report.netProfit(), new Font(Font.HELVETICA, 11, Font.BOLD)));
        document.add(new Paragraph("Visible series: " + String.join(", ", series) + " (revenue: green solid line; expenses: orange dashed line; net profit: purple dotted line)", new Font(Font.HELVETICA, 9)));
        if (report.count() == 0) {
            document.add(new Paragraph("No recorded activity", new Font(Font.HELVETICA, 10)));
        }
        PdfPTable chart = new PdfPTable(1);
        chart.setWidthPercentage(100);
        PdfPCell canvas = new PdfPCell();
        canvas.setFixedHeight(225);
        canvas.setBorder(Rectangle.NO_BORDER);
        canvas.setCellEvent((cell, position, canvases) -> drawChart(canvases[PdfPTable.LINECANVAS], position, report, series));
        chart.addCell(canvas);
        document.add(chart);
        List<String> visible = List.of("revenue", "expenses", "netProfit").stream().filter(series::contains).toList();
        PdfPTable data = new PdfPTable(visible.size() + 1);
        data.setWidthPercentage(100);
        data.setSpacingBefore(8);
        data.addCell("Month");
        visible.forEach(data::addCell);
        data.setHeaderRows(1);
        for (FinancialReport.Month month : report.months()) {
            YearMonth ym = YearMonth.parse(month.month());
            boolean partial = (filter.from() != null && YearMonth.from(filter.from()).equals(ym) && filter.from().getDayOfMonth() > 1)
                    || (filter.to() != null && YearMonth.from(filter.to()).equals(ym) && filter.to().getDayOfMonth() < ym.lengthOfMonth());
            data.addCell(month.month() + (partial ? " (partial)" : ""));
            for (String name : visible) {
                data.addCell(switch (name) {
                    case "revenue" -> month.revenue();
                    case "expenses" -> month.expenses();
                    default -> month.netProfit();
                });
            }
        }
        document.add(data);
        document.close();
        return bytes.toByteArray();
    }

    private void drawChart(PdfContentByte canvas, Rectangle rectangle, FinancialReport report, Set<String> visible) {
        List<FinancialReport.Month> months = report.months();
        double low = 0;
        double high = 0;
        for (FinancialReport.Month month : months) {
            for (String name : visible) {
                double value = value(month, name);
                low = Math.min(low, value);
                high = Math.max(high, value);
            }
        }
        if (high == low) {
            high = low + 1;
        }
        float left = rectangle.getLeft() + 72;
        float bottom = rectangle.getBottom() + 25;
        float width = rectangle.getWidth() - 84;
        float height = rectangle.getHeight() - 40;
        double range = high - low;
        float zero = bottom + (float) ((-low / range) * height);
        canvas.saveState();
        canvas.setColorStroke(Color.GRAY);
        canvas.moveTo(left, bottom);
        canvas.lineTo(left, bottom + height);
        canvas.moveTo(left, zero);
        canvas.lineTo(left + width, zero);
        canvas.stroke();
        canvas.beginText();
        canvas.setFontAndSize(CHART_FONT, 8);
        canvas.showTextAligned(Element.ALIGN_RIGHT, BigDecimal.valueOf(high).stripTrailingZeros().toPlainString(), left - 4, bottom + height - 3, 0);
        canvas.showTextAligned(Element.ALIGN_RIGHT, BigDecimal.valueOf(low).stripTrailingZeros().toPlainString(), left - 4, bottom, 0);
        canvas.endText();
        float groupWidth = width / Math.max(1, months.size());
        Color[] colors = {new Color(23, 106, 81), new Color(202, 138, 75), new Color(140, 120, 180)};
        for (int series = 0; series < 3; series++) {
            String name = List.of("revenue", "expenses", "netProfit").get(series);
            if (!visible.contains(name)) {
                continue;
            }
            canvas.setColorFill(colors[series]);
            canvas.setColorStroke(colors[series]);
            canvas.setLineWidth(1.7f);
            canvas.setLineDash(switch (name) {
                case "expenses" -> new float[]{6, 4};
                case "netProfit" -> new float[]{2, 4};
                default -> new float[0];
            }, 0);
            for (int i = 0; i < months.size(); i++) {
                float x = left + (i + .5f) * groupWidth;
                float y = bottom + (float) ((value(months.get(i), name) - low) / range * height);
                if (i == 0) {
                    canvas.moveTo(x, y);
                } else {
                    canvas.lineTo(x, y);
                }
            }
            canvas.stroke();
            for (int i = 0; i < months.size(); i++) {
                float x = left + (i + .5f) * groupWidth;
                float y = bottom + (float) ((value(months.get(i), name) - low) / range * height);
                canvas.circle(x, y, 2);
                canvas.fill();
            }
        }
        canvas.beginText();
        canvas.setFontAndSize(CHART_FONT, 8);
        for (int i = 0; i < months.size(); i += Math.max(1, (months.size() + 7) / 8)) {
            canvas.showTextAligned(Element.ALIGN_CENTER, months.get(i).month(), left + (i + .5f) * groupWidth, bottom - 14, 0);
        }
        canvas.endText();
        canvas.restoreState();
    }

    private double value(FinancialReport.Month month, String series) {
        return new BigDecimal(switch (series) {
            case "revenue" -> month.revenue();
            case "expenses" -> month.expenses();
            default -> month.netProfit();
        }).doubleValue();
    }
}
