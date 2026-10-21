package com.dfoi.drfamilyoi.drug;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrugCsvTest {

    private static CsvReader reader(String s) {
        return new CsvReader(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void parsesQuotesCommasNewlinesAndBom() throws IOException {
        try (CsvReader r = reader("\uFEFFa,b,c\r\n1,\"x, y\",\"line1\nline2\"\n\n\"he said \"\"hi\"\"\",,z")) {
            assertEquals(List.of("a", "b", "c"), r.next());
            assertEquals(List.of("1", "x, y", "line1\nline2"), r.next());
            assertEquals(List.of(""), r.next());                       // dòng trống
            assertEquals(List.of("he said \"hi\"", "", "z"), r.next());
            assertNull(r.next());
        }
    }

    @Test
    void unclosedQuoteIsAFormatError() throws IOException {
        try (CsvReader r = reader("a,b\n1,\"oops")) {
            r.next();
            assertThrows(CsvReader.CsvFormatException.class, r::next);
        }
    }

    @Test
    void invalidUtf8IsRejected() throws IOException {
        byte[] bad = {'a', ',', (byte) 0xC3, (byte) 0x28, '\n'};
        try (CsvReader r = new CsvReader(new ByteArrayInputStream(bad))) {
            assertThrows(CharacterCodingException.class, r::next);
        }
    }

    @Test
    void templateMatchesColumnsAndHasTwoRowsOfTheRightWidth() throws IOException {
        try (InputStream in = new ClassPathResource("templates/drug-import-template.csv").getInputStream(); CsvReader r = new CsvReader(in)) {
            assertEquals(DrugColumns.TEMPLATE, r.next());
            for (int i = 0; i < 2; i++) {
                List<String> row = r.next();
                assertNotNull(row);
                assertEquals(DrugColumns.TEMPLATE.size(), row.size());
                assertNull(DrugColumns.checkSoDangKy(row.get(0)));
                for (int c = 0; c < row.size(); c++) {
                    DrugColumns.convert(DrugColumns.TEMPLATE.get(c), row.get(c), true);   // không ném
                }
            }
        }
    }

    @Test
    void soDangKyIsAlwaysAStringAndScientificIsRejected() {
        assertNull(DrugColumns.checkSoDangKy("VD-12345-11"));
        assertNull(DrugColumns.checkSoDangKy("893110012345"));
        assertNull(DrugColumns.checkSoDangKy("QLĐB-123-12"));
        assertTrue(DrugColumns.checkSoDangKy("8.9311E+11").contains("khoa học"));
        assertTrue(DrugColumns.checkSoDangKy("8.9311E11").contains("khoa học"));
        assertNotNull(DrugColumns.checkSoDangKy(""));
        assertNotNull(DrugColumns.checkSoDangKy("VN\"1"));
        assertNotNull(DrugColumns.checkSoDangKy("a{b}"));
        assertNotNull(DrugColumns.checkSoDangKy("x".repeat(51)));
    }

    @Test
    void convertValidatesDatesBooleansAndIntegers() {
        assertEquals("2024-01-31T00:00:00Z", DrugColumns.convert("ngay_cap_so_dang_ky", "2024-01-31", true));
        assertNull(DrugColumns.convert("ngay_cap_so_dang_ky", "  ", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("ngay_cap_so_dang_ky", "31/01/2024", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("ngay_cap_so_dang_ky", "2024-02-30", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("ngay_cap_so_dang_ky", "2024-01-31T00:00:00Z", true));
        assertEquals("2024-01-31T00:00Z", DrugColumns.convert("ngay_cap_so_dang_ky", "2024-01-31T00:00:00Z", false));   // PUT chấp nhận timestamp GET trả về
        assertEquals(true, DrugColumns.convert("is_active", "TRUE", true));
        assertEquals(false, DrugColumns.convert("is_het_han", "false", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("is_active", "1", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("is_active", true, true));
        assertEquals(true, DrugColumns.convert("is_active", true, false));
        assertEquals(3, DrugColumns.convert("phan_loai_thuoc_enum", "3", true));
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("phan_loai_thuoc_enum", "3.5", true));

        // Kiểm tra độ dài cột thuốc và detail
        assertEquals(500, ((String) DrugColumns.convert("ten_thuoc", "A".repeat(500), true)).length());
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("ten_thuoc", "A".repeat(501), true));

        assertEquals(20_000, ((String) DrugColumns.convert("indications", "D".repeat(20_000), true)).length());
        assertThrows(IllegalArgumentException.class, () -> DrugColumns.convert("indications", "D".repeat(20_001), true));
    }

    @Test
    void keywordIsSanitisedForPostgrestFilters() {
        assertEquals("a b c d e f", DrugAdminService.keyword("a,b(c)d*e%f"));
        assertEquals("paracetamol", DrugAdminService.keyword("  paracetamol "));
        assertFalse(DrugAdminService.keyword("x{y}\"z\\").matches(".*[{}\"\\\\].*"));
        assertEquals(100, DrugAdminService.keyword("a".repeat(500)).length());
        assertEquals("", DrugAdminService.keyword(null));
    }
}
