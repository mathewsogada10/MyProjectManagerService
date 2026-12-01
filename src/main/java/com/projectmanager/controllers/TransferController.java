package com.projectmanager.controllers;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.projectmanager.services.TransferService;
import com.projectmanager.utilities.DomainException;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {
    private final TransferService service;
    private final ObjectMapper mapper;

    public TransferController(TransferService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam String format) {
        byte[] file = service.export(format);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=project-finance-" + LocalDate.now() + ("csv".equals(format) ? ".zip" : ".sqlite"))
                .body(file);
    }

    @PostMapping("/preview")
    public TransferService.Preview preview(@RequestParam MultipartFile file) throws IOException {
        return service.preview(file.getBytes());
    }

    @PostMapping("/import")
    public TransferService.ImportResult importData(@RequestParam MultipartFile file,
            @RequestParam(defaultValue = "{}") String choices, @RequestParam(defaultValue = "false") boolean adoptWorkspace) throws IOException {
        Map<String, String> parsed;
        try {
            parsed = mapper.readValue(choices, new TypeReference<Map<String, String>>() { });
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new DomainException("Import choices must be a JSON object");
        }
        if (parsed == null) {
            throw new DomainException("Import choices must be a JSON object");
        }
        return service.importData(file.getBytes(), parsed, adoptWorkspace);
    }
}
