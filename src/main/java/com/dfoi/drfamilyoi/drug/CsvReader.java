package com.dfoi.drfamilyoi.drug;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Đọc từng bản ghi CSV (dấu phẩy, nháy kép, xuống dòng trong ô được trích dẫn) mà không nạp cả file.
 * UTF-8 nghiêm ngặt: byte sai làm {@code next()} ném {@link java.nio.charset.CharacterCodingException}.
 * BOM đầu file được bỏ qua.
 */
final class CsvReader implements Closeable {

    /** File sai cấu trúc (ví dụ dấu nháy không đóng), lý do hiển thị được cho người dùng. */
    static final class CsvFormatException extends RuntimeException {
        CsvFormatException(String message) { super(message); }
    }

    private static final int MAX_RECORD_CHARS = 200_000;

    private final Reader in;
    private int pending = -2;
    private boolean first = true;

    CsvReader(InputStream stream) {
        this.in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)), 8192);
    }

    /** Bản ghi kế tiếp, hoặc null khi hết file. Dòng trống trả về danh sách một phần tử rỗng. */
    List<String> next() throws IOException {
        List<String> fields = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        boolean quoted = false;
        boolean any = false;
        int length = 0;
        int c;
        while ((c = read()) != -1) {
            if (first) {
                first = false;
                if (c == '\uFEFF') continue;
            }
            any = true;
            if (++length > MAX_RECORD_CHARS) throw new CsvFormatException("Một dòng CSV quá dài hoặc có dấu nháy kép không được đóng");
            if (inQuotes) {
                if (c == '"') {
                    int n = read();
                    if (n == '"') {
                        cell.append('"');
                    } else {
                        inQuotes = false;
                        pending = n;
                    }
                } else {
                    cell.append((char) c);
                }
            } else if (c == '"' && cell.length() == 0 && !quoted) {
                inQuotes = true;
                quoted = true;
            } else if (c == ',') {
                fields.add(cell.toString());
                cell.setLength(0);
                quoted = false;
            } else if (c == '\n' || c == '\r') {
                if (c == '\r') {
                    int n = read();
                    if (n != '\n') pending = n;
                }
                fields.add(cell.toString());
                return fields;
            } else {
                cell.append((char) c);
            }
        }
        if (inQuotes) throw new CsvFormatException("File CSV có dấu nháy kép không được đóng");
        if (!any) return null;
        fields.add(cell.toString());
        return fields;
    }

    private int read() throws IOException {
        if (pending != -2) {
            int p = pending;
            pending = -2;
            return p;
        }
        return in.read();
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
