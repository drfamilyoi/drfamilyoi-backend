package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.drug.DrugAdminService;
import com.dfoi.drfamilyoi.drug.DrugImportService;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.PharmacistService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** DFOI-21: quản trị dữ liệu thuốc (bảng commercial_drugs). Tất cả endpoint chỉ dành cho ADMIN. */
@Tag(name = "Drug Management", description = "Quản lý dữ liệu thuốc thương mại (ADMIN)")
@RestController
public class DrugAdminController {

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final String TEMPLATE_RESOURCE = "templates/drug-import-template.csv";

    private final DrugAdminService drugs;
    private final DrugImportService imports;
    private final PharmacistService pharmacists;

    public DrugAdminController(DrugAdminService drugs, DrugImportService imports, PharmacistService pharmacists) {
        this.drugs = drugs;
        this.imports = imports;
        this.pharmacists = pharmacists;
    }

    @Operation(summary = "Danh sách thuốc, phân trang ở server (page bắt đầu từ 1, size mặc định 20, tối đa 100)")
    @GetMapping("/admin/drugs")
    public Map<String, Object> list(@AuthenticationPrincipal Jwt jwt,
                                    @RequestParam(required = false) String search,
                                    @RequestParam(required = false) Integer page,
                                    @RequestParam(required = false) Integer size,
                                    @RequestParam(required = false) Boolean isActive,
                                    @RequestParam(required = false) Boolean isHetHan,
                                    @RequestParam(required = false) String phanLoaiThuoc,
                                    @RequestParam(required = false) String sortBy,
                                    @RequestParam(required = false) String sortDir) {
        checkAdminRole(jwt);
        return drugs.list(search, page, size, isActive, isHetHan, phanLoaiThuoc, sortBy, sortDir);
    }

    @Operation(summary = "Tải file CSV mẫu để nhập thuốc")
    @GetMapping("/admin/drugs/import/template")
    public ResponseEntity<byte[]> template(@AuthenticationPrincipal Jwt jwt) throws IOException {
        checkAdminRole(jwt);
        byte[] body;
        try (InputStream in = new ClassPathResource(TEMPLATE_RESOURCE).getInputStream()) {
            byte[] csv = in.readAllBytes();
            body = new byte[BOM.length + csv.length];   // BOM để Excel đọc đúng UTF-8
            System.arraycopy(BOM, 0, body, 0, BOM.length);
            System.arraycopy(csv, 0, body, BOM.length, csv.length);
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("drug_import_template.csv").build().toString())
                .body(body);
    }

    @Operation(summary = "Lấy số liệu thống kê tổng quan về thuốc (tổng số, đang lưu hành, ngừng lưu hành, hết hạn SĐK)")
    @GetMapping("/admin/drugs/stats")
    public Map<String, Object> stats(@AuthenticationPrincipal Jwt jwt) {
        checkAdminRole(jwt);
        return drugs.stats();
    }

    @Operation(summary = "Chi tiết một thuốc kèm monograph lâm sàng (nếu có)")
    @GetMapping("/admin/drugs/{id}")
    public JsonNode detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        checkAdminRole(jwt);
        return drugs.detail(id);
    }

    @Operation(summary = "Sửa các trường được phép của một thuốc (không sửa id, created_at)")
    @PutMapping("/admin/drugs/{id}")
    public JsonNode update(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                           @RequestBody Map<String, Object> body) {
        checkAdminRole(jwt);
        return drugs.update(jwt.getSubject(), id, body);
    }

    @Operation(summary = "Bật/tắt thuốc (is_active). Không có xóa cứng")
    @PatchMapping("/admin/drugs/{id}/active")
    public JsonNode setActive(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody Map<String, Object> body) {
        checkAdminRole(jwt);
        Object value = body == null ? null : body.containsKey("isActive") ? body.get("isActive") : body.get("is_active");
        if (!(value instanceof Boolean active)) throw HttpError.badRequest("isActive phải là true hoặc false");
        return drugs.setActive(jwt.getSubject(), id, active);
    }

    @Operation(summary = "Nhập thuốc từ CSV (multipart, trường 'file'); khóa trùng là so_dang_ky")
    @PostMapping(value = "/admin/drugs/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> importCsv(@AuthenticationPrincipal Jwt jwt, @RequestParam("file") MultipartFile file) {
        checkAdminRole(jwt);
        return imports.importCsv(jwt.getSubject(), file);
    }

    private void checkAdminRole(Jwt jwt) {
        if (!pharmacists.isAdmin(jwt.getSubject())) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
