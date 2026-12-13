package com.dfoi.drfamilyoi.drug;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * DFOI-21: nhập thuốc và chi tiết thuốc từ CSV. Khóa nhận biết trùng là {@code so_dang_ky}.
 * Đảm bảo ACID theo từng dòng qua RPC {@code import_drug_batch}: thuốc và detail cùng thành công
 * hoặc cùng rollback, không bao giờ ghi dở (AC5).
 */
@Service
public class DrugImportService {

    private static final Logger log = LoggerFactory.getLogger(DrugImportService.class);

    static final long MAX_BYTES = 20L * 1024 * 1024;
    static final int MAX_ROWS = 10_000;
    static final int BATCH = 100;
    private static final String RPC_IMPORT = "/rest/v1/rpc/import_drug_batch";

    private final SupabaseClients supabase;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public DrugImportService(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /** Một dòng hợp lệ chuẩn bị gửi RPC: số dòng trong file, so_dang_ky, dữ liệu thuốc và dữ liệu chi tiết. */
    private record Candidate(int row, String soDangKy, Map<String, Object> drug, Map<String, Object> detail) { }

    private static final class Counters {
        int created;
        int updated;
    }

    public Map<String, Object> importCsv(String adminId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw HttpError.badRequest("Chưa chọn tệp CSV hoặc tệp rỗng");
        if (file.getSize() > MAX_BYTES) {
            throw HttpError.badRequest(String.format("Tệp nặng %.1f MB, vượt giới hạn 20 MB. Hãy tách thành nhiều tệp nhỏ hơn.",
                    file.getSize() / 1024.0 / 1024.0));
        }
        if (!running.compareAndSet(false, true)) {
            throw new HttpError(HttpStatus.CONFLICT, "Đang có một tệp được nhập, vui lòng thử lại sau");
        }
        try {
            // Pass 1: Kiểm tra cấu trúc header và đếm tổng số dòng dữ liệu
            List<String> header;
            int rows = 0;
            try (Reader reader = createReader(file);
                 CSVParser parser = csvFormat().parse(reader)) {
                Iterator<CSVRecord> it = parser.iterator();
                if (!it.hasNext()) throw HttpError.badRequest("Tệp thiếu dòng tiêu đề");
                header = readHeader(it.next());
                while (it.hasNext()) {
                    CSVRecord r = it.next();
                    if (!isBlank(r)) rows++;
                }
            }
            if (rows == 0) throw HttpError.badRequest("Tệp không có dòng dữ liệu nào");
            if (rows > MAX_ROWS) {
                throw HttpError.badRequest("Tệp có " + rows + " dòng dữ liệu, vượt giới hạn " + MAX_ROWS
                        + " dòng. Hãy tách thành nhiều tệp nhỏ hơn.");
            }

            // Pass 2: Xử lý theo từng batch 100 dòng
            log.info("[drug-import] admin={} rows={}", adminId, rows);
            Counters counters = new Counters();
            List<Map<String, Object>> rejected = new ArrayList<>();
            Map<String, Integer> firstRowOf = new HashMap<>();

            try (Reader reader = createReader(file);
                 CSVParser parser = csvFormat().parse(reader)) {
                Iterator<CSVRecord> it = parser.iterator();
                if (it.hasNext()) it.next(); // bỏ qua header

                List<Candidate> batch = new ArrayList<>();
                int rowNo = 1; // dòng tiêu đề = 1
                while (it.hasNext()) {
                    rowNo++;
                    CSVRecord r = it.next();
                    if (isBlank(r)) continue;
                    parseRecord(rowNo, header, r, firstRowOf, batch, rejected);
                    if (batch.size() >= BATCH) {
                        processBatch(batch, counters, rejected);
                        batch.clear();
                    }
                }
                if (!batch.isEmpty()) {
                    processBatch(batch, counters, rejected);
                }
            }

            rejected.sort((a, b) -> Integer.compare((int) a.get("row"), (int) b.get("row")));
            log.info("[drug-import] done rows={} created={} updated={} rejected={}",
                    rows, counters.created, counters.updated, rejected.size());

            Map<String, Object> report = new LinkedHashMap<>();
            report.put("total_rows", rows);
            report.put("created", counters.created);
            report.put("updated", counters.updated);
            report.put("rejected", rejected.size());
            report.put("rejected_rows", rejected);
            return report;
        } catch (CharacterCodingException e) {
            throw HttpError.badRequest("Tệp phải được mã hóa UTF-8");
        } catch (java.io.UncheckedIOException e) {
            if (e.getCause() instanceof CharacterCodingException) {
                throw HttpError.badRequest("Tệp phải được mã hóa UTF-8");
            }
            log.warn("[drug-import] lỗi parse CSV: {}", e.getMessage());
            throw HttpError.badRequest("Không đọc được tệp CSV hoặc định dạng dấu nháy kép không hợp lệ");
        } catch (IOException e) {
            log.warn("[drug-import] không đọc được tệp: {}", e.getClass().getSimpleName());
            throw HttpError.badRequest("Không đọc được tệp CSV hoặc định dạng dấu nháy kép không hợp lệ");
        } finally {
            running.set(false);
        }
    }

    private static CSVFormat csvFormat() {
        return CSVFormat.DEFAULT.builder()
                .setIgnoreEmptyLines(false)
                .setTrim(false)
                .build();
    }

    private static Reader createReader(MultipartFile file) throws IOException {
        InputStream raw = file.getInputStream();
        PushbackInputStream pb = new PushbackInputStream(raw, 3);
        byte[] bom = new byte[3];
        int n = pb.read(bom, 0, 3);
        if (n == 3 && bom[0] == (byte) 0xEF && bom[1] == (byte) 0xBB && bom[2] == (byte) 0xBF) {
            // BOM skipped
        } else if (n > 0) {
            pb.unread(bom, 0, n);
        }
        return new BufferedReader(new InputStreamReader(pb,
                StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)), 16384);
    }

    private List<String> readHeader(CSVRecord record) {
        if (isBlank(record)) throw HttpError.badRequest("Tệp thiếu dòng tiêu đề");
        List<String> header = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> unknown = new ArrayList<>();
        List<String> duplicated = new ArrayList<>();

        for (int i = 0; i < record.size(); i++) {
            String raw = record.get(i);
            String name = raw.trim().toLowerCase();
            header.add(name);
            if (!DrugColumns.TEMPLATE.contains(name)) unknown.add(clip(name));
            else if (!seen.add(name)) duplicated.add(name);
        }

        if (record.size() == 1 && record.get(0).contains(";")) {
            throw HttpError.badRequest("Tiêu đề dùng dấu chấm phẩy; hãy lưu CSV với dấu phẩy (,) làm ký tự phân cách");
        }
        List<String> missing = DrugColumns.REQUIRED.stream().filter(c -> !seen.contains(c)).sorted().toList();
        if (!missing.isEmpty()) throw HttpError.badRequest("Thiếu cột bắt buộc: " + String.join(", ", missing));
        if (!unknown.isEmpty()) throw HttpError.badRequest("Cột không thuộc template: " + String.join(", ", unknown));
        if (!duplicated.isEmpty()) throw HttpError.badRequest("Cột bị lặp trong tiêu đề: " + String.join(", ", duplicated));
        return header;
    }

    private void parseRecord(int row, List<String> header, CSVRecord record, Map<String, Integer> firstRowOf,
                             List<Candidate> batch, List<Map<String, Object>> rejected) {
        String sdk = "";
        try {
            Map<String, Object> drugValues = new LinkedHashMap<>();
            Map<String, Object> detailValues = new LinkedHashMap<>();

            for (int i = 0; i < record.size(); i++) {
                if (i >= header.size()) {
                    if (!record.get(i).isBlank()) throw new IllegalArgumentException("Dòng có nhiều cột hơn tiêu đề (" + header.size() + ")");
                    continue;
                }
                String column = header.get(i);
                String rawVal = record.get(i);
                if (column.equals("so_dang_ky")) sdk = rawVal.trim();

                Object value = DrugColumns.convert(column, rawVal, true);
                if (value != null) {
                    if (DrugColumns.DETAIL_COLUMNS.contains(column)) {
                        detailValues.put(column, value);
                    } else {
                        drugValues.put(column, value);
                    }
                }
            }

            if (sdk.isEmpty()) throw new IllegalArgumentException("Thiếu so_dang_ky");
            String sdkError = DrugColumns.checkSoDangKy(sdk);
            if (sdkError != null) throw new IllegalArgumentException(sdkError);
            if (!drugValues.containsKey("ten_thuoc")) throw new IllegalArgumentException("Thiếu ten_thuoc");

            Integer earlier = firstRowOf.get(sdk);
            if (earlier != null) throw new IllegalArgumentException("so_dang_ky trùng với dòng " + earlier + " trong cùng tệp");
            firstRowOf.put(sdk, row);

            batch.add(new Candidate(row, sdk, drugValues, detailValues));
        } catch (IllegalArgumentException e) {
            rejected.add(reject(row, sdk, e.getMessage()));
        }
    }

    private void processBatch(List<Candidate> batch, Counters counters, List<Map<String, Object>> rejected) {
        List<Map<String, Object>> rowsPayload = new ArrayList<>();
        for (Candidate c : batch) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("row_num", c.row());
            item.put("so_dang_ky", c.soDangKy());
            item.put("drug", c.drug());
            item.put("detail", c.detail());
            rowsPayload.add(item);
        }

        JsonNode results;
        try {
            results = supabase.asAdmin().post()
                    .uri(RPC_IMPORT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(Map.of("p_rows", rowsPayload))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (PostgrestException pe) {
            if (pe.getStatus().value() == 404 || "42883".equals(pe.getCode())) {
                throw HttpError.badRequest("Cần chạy script docs/sql/02_import_drug.sql trên Supabase để kích hoạt hàm RPC import_drug_batch.");
            }
            log.warn("[drug-import] DB từ chối batch {} dòng (status={}): {}", batch.size(), pe.getStatus().value(), pe.getMessage());
            for (Candidate c : batch) {
                rejected.add(reject(c.row(), c.soDangKy(), "Cơ sở dữ liệu từ chối: " + pe.getMessage()));
            }
            return;
        } catch (RuntimeException e) {
            log.warn("[drug-import] lỗi kết nối khi ghi batch {} dòng: {}", batch.size(), e.getClass().getSimpleName());
            for (Candidate c : batch) {
                rejected.add(reject(c.row(), c.soDangKy(),
                        "Lỗi kết nối khi gửi dữ liệu lên database, không xác định được dòng đã vào chưa; vui lòng kiểm tra lại"));
            }
            return;
        }

        if (results == null || !results.isArray()) {
            for (Candidate c : batch) {
                rejected.add(reject(c.row(), c.soDangKy(), "Kết quả trả về từ database không hợp lệ"));
            }
            return;
        }

        Map<Integer, Candidate> candidateMap = new HashMap<>();
        for (Candidate c : batch) candidateMap.put(c.row(), c);

        for (JsonNode res : results) {
            int row = res.path("row").asInt(-1);
            String sdk = res.path("so_dang_ky").asString("");
            boolean success = res.path("success").asBoolean(false);
            if (success) {
                boolean isNew = res.path("is_new").asBoolean(false);
                if (isNew) counters.created++;
                else counters.updated++;
            } else {
                String error = res.path("error").asString("Lỗi không xác định khi lưu dòng");
                rejected.add(reject(row, sdk, error));
            }
            candidateMap.remove(row);
        }

        // Bất kỳ dòng nào trong batch không có kết quả trả về từ RPC
        for (Candidate unhandled : candidateMap.values()) {
            rejected.add(reject(unhandled.row(), unhandled.soDangKy(), "Không nhận được phản hồi từ database cho dòng này"));
        }
    }

    private static Map<String, Object> reject(int row, String soDangKy, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", row);
        m.put("so_dang_ky", soDangKy);
        m.put("reason", reason);
        return m;
    }

    private static boolean isBlank(CSVRecord record) {
        for (int i = 0; i < record.size(); i++) {
            if (!record.get(i).isBlank()) return false;
        }
        return true;
    }

    private static String clip(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }
}
