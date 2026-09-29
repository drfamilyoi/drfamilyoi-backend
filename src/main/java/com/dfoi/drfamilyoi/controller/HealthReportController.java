package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.TemporaryHealthReportService;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.time.Instant;

@RestController
@RequestMapping("/health-reports")
public class HealthReportController {

    private final TemporaryHealthReportService reports;

    public HealthReportController(TemporaryHealthReportService reports) {
        this.reports = reports;
    }

    @PostMapping(path = "/temporary", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CreateTemporaryReportResponse> create(
            @AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) throw HttpError.badRequest("PDF file is required");
        if (file.getSize() > TemporaryHealthReportService.MAX_PDF_BYTES) {
            throw new HttpError(HttpStatus.PAYLOAD_TOO_LARGE, "PDF file exceeds 5 MB");
        }
        TemporaryHealthReportService.CreatedReport created = reports.create(jwt.getSubject(), file.getBytes());
        String downloadUrl = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/health-reports/download/{token}")
                .buildAndExpand(created.token())
                .toUriString();
        return ResponseEntity.status(HttpStatus.CREATED).body(new CreateTemporaryReportResponse(
                downloadUrl, created.expiresAt(), created.expiresInSeconds()));
    }

    @GetMapping(path = "/download/{token}", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> download(@PathVariable String token) {
        return reports.find(token)
                .map(report -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_PDF)
                        .contentLength(report.bytes().length)
                        .cacheControl(CacheControl.noStore())
                        .header(HttpHeaders.PRAGMA, "no-cache")
                        .header(HttpHeaders.EXPIRES, "0")
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.attachment().filename(report.filename()).build().toString())
                        .body(report.bytes()))
                .orElseGet(() -> ResponseEntity.notFound()
                        .cacheControl(CacheControl.noStore())
                        .header(HttpHeaders.PRAGMA, "no-cache")
                        .header(HttpHeaders.EXPIRES, "0")
                        .build());
    }

    public record CreateTemporaryReportResponse(
            String downloadUrl,
            Instant expiresAt,
            long expiresInSeconds) {}
}
