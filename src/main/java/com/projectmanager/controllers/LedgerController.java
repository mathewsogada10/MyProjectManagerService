package com.projectmanager.controllers;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.FinancialReport;
import com.projectmanager.models.ReportFilter;
import com.projectmanager.models.Snapshot;
import com.projectmanager.models.Workspace;
import com.projectmanager.services.LedgerService;
import com.projectmanager.services.ReportService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class LedgerController {
    private final LedgerService ledger;
    private final ReportService reports;

    public LedgerController(LedgerService ledger, ReportService reports) {
        this.ledger = ledger;
        this.reports = reports;
    }

    @GetMapping("/data")
    public Snapshot data() {
        return ledger.snapshot().live();
    }

    @PutMapping("/workspace")
    public Workspace workspace(@RequestBody Workspace body) {
        return ledger.updateWorkspace(body);
    }

    @PostMapping("/{kind:projects|categories|transactions}")
    @ResponseStatus(HttpStatus.CREATED)
    public DomainRecord create(@PathVariable EntityKind kind, @RequestBody ObjectNode body) {
        return ledger.save(kind, null, body);
    }

    @PutMapping("/{kind:projects|categories|transactions}/{id}")
    public DomainRecord update(@PathVariable EntityKind kind, @PathVariable String id, @RequestBody ObjectNode body) {
        return ledger.save(kind, id, body);
    }

    @DeleteMapping("/{kind:projects|categories|transactions}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable EntityKind kind, @PathVariable String id, @RequestParam long revision) {
        ledger.delete(kind, id, revision);
    }

    @GetMapping("/report")
    public FinancialReport report(@RequestParam Map<String, String> parameters) {
        return reports.report(ledger.snapshot(), ReportFilter.parse(parameters));
    }
}
