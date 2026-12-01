package com.projectmanager.controllers;

import com.projectmanager.services.ExportService;
import com.projectmanager.services.LedgerService;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/exports")
public class ExportController {
    private final LedgerService ledger;
    private final ExportService exports;

    public ExportController(LedgerService ledger, ExportService exports) {
        this.ledger = ledger;
        this.exports = exports;
    }

    @GetMapping("/xlsx")
    public ResponseEntity<byte[]> excel(@RequestParam Map<String, String> params) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=financial-records-" + LocalDate.now() + ".xlsx")
                .body(exports.excel(ledger.snapshot(), params));
    }

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> pdf(@RequestParam Map<String, String> params) {
        Set<String> series = Arrays.stream(params.getOrDefault("series", "revenue,expenses,netProfit").split(","))
                .filter(s -> !s.isBlank()).collect(Collectors.toSet());
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=financial-trends-" + LocalDate.now() + ".pdf")
                .body(exports.pdf(ledger.snapshot(), params, series));
    }
}
