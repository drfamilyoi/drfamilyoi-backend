package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.service.ApplicationPrecheck.CchnText;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Check;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Entered;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.IdText;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.StoredFile;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static com.dfoi.drfamilyoi.service.ApplicationPrecheck.FAILED;
import static com.dfoi.drfamilyoi.service.ApplicationPrecheck.NEEDS_REVIEW;
import static com.dfoi.drfamilyoi.service.ApplicationPrecheck.PASSED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DFOI-336: the pre-check rules, one AC at a time. */
class ApplicationPrecheckTest {

    static byte[] png(int w, int h) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    static final Entered ENTERED = new Entered("Trần Minh Khoa", "257/CCHN-D-SYT-ĐNA", "Sở Y tế Đà Nẵng",
            LocalDate.of(2019, 5, 20), 2019);
    static final CchnText CCHN = new CchnText(true, "SỞ Y TẾ THÀNH PHỐ ĐÀ NẴNG", "257/CCHN-D-SYT-ĐNA",
            "TRẦN MINH KHOA", "1990-01-02", "048090000123", "2019-05-20", "Dược sĩ đại học", "Nhà thuốc");
    static final IdText ID = new IdText(true, "048090000123", "TRẦN MINH KHOA", "1990-01-02");

    static Check find(List<Check> checks, String key) {
        return checks.stream().filter(c -> c.key().equals(key)).findFirst().orElseThrow();
    }

    // AC2 · count
    @Test
    void countNeedsCchnBothIdSidesAndAPortrait() {
        assertEquals(PASSED, ApplicationPrecheck.count("u/cchn.jpg", List.of("u/a.jpg", "u/b.jpg"), "u/p.jpg").status());
        Check oneSide = ApplicationPrecheck.count("u/cchn.jpg", List.of("u/a.jpg"), "u/p.jpg");
        assertEquals(FAILED, oneSide.status());
        assertEquals("Thiếu CCCD mặt sau", oneSide.reason());
        Check nothing = ApplicationPrecheck.count(null, List.of(), "");
        assertEquals("Thiếu CCHN, CCCD mặt trước và mặt sau, ảnh chân dung", nothing.reason());
    }

    // AC2 · format by magic bytes, not by extension
    @Test
    void formatComparesContentWithTheExtension() throws IOException {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
        assertEquals(PASSED, ApplicationPrecheck.format(List.of(new StoredFile("CCHN", "u/c.png", png(10, 10)))).status());
        Check renamed = ApplicationPrecheck.format(List.of(new StoredFile("CCHN", "u/c.png", jpeg)));
        assertEquals(FAILED, renamed.status());
        assertEquals("CCHN: đuôi .png nhưng nội dung là JPG", renamed.reason());
        Check text = ApplicationPrecheck.format(List.of(new StoredFile("Ảnh chân dung", "u/p.jpg", "hello".getBytes())));
        assertEquals("Ảnh chân dung: không phải JPG, PNG, WEBP hoặc PDF", text.reason());
        Check missing = ApplicationPrecheck.format(List.of(new StoredFile("CCCD mặt sau", "u/b.jpg", null)));
        assertEquals("CCCD mặt sau: không tìm thấy tệp", missing.reason());
    }

    // AC2 · size and resolution
    @Test
    void sizeRefusesOversizedFilesAndTinyPhotos() throws IOException {
        assertEquals(PASSED, ApplicationPrecheck.size(List.of(new StoredFile("CCHN", "u/c.png", png(800, 700)))).status());
        Check tiny = ApplicationPrecheck.size(List.of(new StoredFile("CCHN", "u/c.png", png(300, 400))));
        assertEquals(FAILED, tiny.status());
        assertEquals("CCHN: ảnh 300×400 px, quá nhỏ để đọc", tiny.reason());
        byte[] big = Arrays.copyOf(png(10, 10), (int) ApplicationPrecheck.MAX_BYTES + 1);
        Check over = ApplicationPrecheck.size(List.of(new StoredFile("CCHN", "u/c.png", big)));
        assertEquals("CCHN: 5,0 MB, tối đa 5 MB", over.reason());
        // A PDF has no image reader here: size only.
        assertEquals(PASSED, ApplicationPrecheck.size(List.of(new StoredFile("CCHN", "u/c.pdf", "%PDF-1.7".getBytes()))).status());
    }

    // AC3 · licence number format
    @Test
    void licenceFormatAcceptsTheTicketSamples() {
        for (String ok : List.of("257/CCHN-D-SYT-TV", "12/CCHN- D- SYT- BG", "599/CCHN-D-SYT-ĐB", "16/HNA-CCHND")) {
            assertEquals(PASSED, ApplicationPrecheck.licenceFormat(ok, null).status(), ok);
        }
        assertEquals(FAILED, ApplicationPrecheck.licenceFormat("04-1198/HCM-CCHN", null).status());
        // Typed right, read wrong: a misread, not a fraud — a human looks.
        CchnText misread = new CchnText(true, "", "257/CCHN-D-SYT-T1", "", "", "", "", "", "");
        assertEquals(NEEDS_REVIEW, ApplicationPrecheck.licenceFormat("257/CCHN-D-SYT-TV", misread).status());
    }

    // AC4 · content match
    @Test
    void contentPassesWhenEverythingAgrees() {
        List<Check> checks = ApplicationPrecheck.content(ENTERED, CCHN, ID);
        assertEquals(PASSED, ApplicationPrecheck.overall(checks), checks.toString());
        assertEquals(List.of("licenceNumber", "issuer", "issuedOn", "nameOnCchn", "nameOnId", "dateOfBirth", "idNumber"),
                checks.stream().map(Check::key).toList());
    }

    @Test
    void contentShowsBothValuesOnAMismatch() {
        CchnText other = new CchnText(true, CCHN.issuer(), "258/CCHN-D-SYT-ĐNA", CCHN.fullName(), CCHN.dateOfBirth(),
                CCHN.idNumber(), "2019-06-20", "", "");
        List<Check> checks = ApplicationPrecheck.content(ENTERED, other, ID);
        Check number = find(checks, "licenceNumber");
        assertEquals(FAILED, number.status());
        assertEquals("257/CCHN-D-SYT-ĐNA", number.entered());
        assertEquals("258/CCHN-D-SYT-ĐNA", number.extracted());
        Check date = find(checks, "issuedOn");
        assertEquals(FAILED, date.status());
        assertEquals("2019-05-20", date.entered());
        assertEquals("2019-06-20", date.extracted());
        assertEquals(FAILED, ApplicationPrecheck.overall(checks));
    }

    @Test
    void anOldApplicationComparesTheYear() {
        Entered old = new Entered("Trần Minh Khoa", "257/CCHN-D-SYT-ĐNA", "Sở Y tế Đà Nẵng", null, 2019);
        assertEquals(PASSED, find(ApplicationPrecheck.content(old, CCHN, ID), "issuedOn").status());
        Entered wrongYear = new Entered("Trần Minh Khoa", "257/CCHN-D-SYT-ĐNA", "Sở Y tế Đà Nẵng", null, 2018);
        assertEquals(FAILED, find(ApplicationPrecheck.content(wrongYear, CCHN, ID), "issuedOn").status());
    }

    @Test
    void anOldNineDigitCmndNeedsReviewNotFailure() {
        CchnText cmnd = new CchnText(true, CCHN.issuer(), CCHN.licenceNumber(), CCHN.fullName(), CCHN.dateOfBirth(),
                "201234567", CCHN.issuedOn(), "", "");
        Check id = find(ApplicationPrecheck.content(ENTERED, cmnd, ID), "idNumber");
        assertEquals(NEEDS_REVIEW, id.status());
        assertEquals("CCHN ghi CMND 9 số cũ — đối chiếu tay", id.reason());
    }

    @Test
    void unreadableFieldsNeedReviewAndAnotherIssuerWordingIsNotAFailure() {
        CchnText blurry = new CchnText(true, "SỞ Y TẾ TỈNH QUẢNG NAM", "", CCHN.fullName(), CCHN.dateOfBirth(),
                CCHN.idNumber(), CCHN.issuedOn(), "", "");
        List<Check> checks = ApplicationPrecheck.content(ENTERED, blurry, ID);
        assertEquals(NEEDS_REVIEW, find(checks, "licenceNumber").status());
        assertEquals(NEEDS_REVIEW, find(checks, "issuer").status());
        assertEquals(NEEDS_REVIEW, ApplicationPrecheck.overall(checks));
    }

    @Test
    void noOcrIsOneNeedsReviewRowAndAWrongDocumentFails() {
        List<Check> none = ApplicationPrecheck.content(ENTERED, null, null);
        assertEquals(1, none.size());
        assertEquals(NEEDS_REVIEW, none.get(0).status());
        CchnText notALicence = new CchnText(false, "", "", "", "", "", "", "", "");
        assertEquals(FAILED, ApplicationPrecheck.overall(ApplicationPrecheck.content(ENTERED, notALicence, ID)));
        IdText notAnId = new IdText(false, "", "", "");
        Check idDoc = find(ApplicationPrecheck.content(ENTERED, CCHN, notAnId), "idDocument");
        assertEquals(FAILED, idDoc.status());
    }

    @Test
    void anotherPersonsIdFails() {
        IdText someoneElse = new IdText(true, "001099000999", "NGUYỄN VĂN A", "1999-09-09");
        List<Check> checks = ApplicationPrecheck.content(ENTERED, CCHN, someoneElse);
        assertEquals(FAILED, find(checks, "nameOnId").status());
        assertEquals(FAILED, find(checks, "dateOfBirth").status());
        assertEquals(FAILED, find(checks, "idNumber").status());
    }

    @Test
    void overallIsTheWorstCheck() {
        Check p = new Check("a", "A", PASSED, null, null, null);
        Check r = new Check("b", "B", NEEDS_REVIEW, "x", null, null);
        Check f = new Check("c", "C", FAILED, "y", null, null);
        assertEquals(PASSED, ApplicationPrecheck.overall(List.of(p)));
        assertEquals(NEEDS_REVIEW, ApplicationPrecheck.overall(List.of(p, r)));
        assertEquals(FAILED, ApplicationPrecheck.overall(List.of(r, f, p)));
        assertTrue(ApplicationPrecheck.issuerKey("SỞ Y TẾ THÀNH PHỐ ĐÀ NẴNG").equals(ApplicationPrecheck.issuerKey("Sở Y tế Đà Nẵng")));
    }

    @Test
    void ambiguousReadsNeedReviewNotFailure() throws IOException {
        CchnText misread = new CchnText(true, CCHN.issuer(), "257/CCHN-D-SYT-T1", CCHN.fullName(), CCHN.dateOfBirth(),
                CCHN.idNumber(), CCHN.issuedOn(), "", "");
        List<Check> checks = ApplicationPrecheck.content(ENTERED, misread, ID);
        assertEquals(NEEDS_REVIEW, find(checks, "licenceNumber").status());
        assertEquals(NEEDS_REVIEW, ApplicationPrecheck.overall(checks));
        Entered plainD = new Entered("Trần Minh Khoa", "257/CCHN-D-SYT-DNA", "Sở Y tế Đà Nẵng", LocalDate.of(2019, 5, 20), 2019);
        assertEquals(PASSED, find(ApplicationPrecheck.content(plainD, CCHN, ID), "licenceNumber").status());
        IdText dmy = new IdText(true, "048090000123", "TRẦN MINH KHOA", "02/01/1990");
        assertEquals(PASSED, find(ApplicationPrecheck.content(ENTERED, CCHN, dmy), "dateOfBirth").status());
        IdText junk = new IdText(true, "048090000123", "TRẦN MINH KHOA", "sinh nam 1990");
        assertEquals(NEEDS_REVIEW, find(ApplicationPrecheck.content(ENTERED, CCHN, junk), "dateOfBirth").status());
        for (String impossible : List.of("1990-02-31", "31/02/1990")) {
            IdText bad = new IdText(true, "048090000123", "TRẦN MINH KHOA", impossible);
            assertEquals(NEEDS_REVIEW, find(ApplicationPrecheck.content(ENTERED, CCHN, bad), "dateOfBirth").status(), impossible);
        }
        byte[] corrupt = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        Check size = ApplicationPrecheck.size(List.of(new StoredFile("CCHN", "u/c.png", corrupt)));
        assertEquals(NEEDS_REVIEW, size.status());
        assertEquals("CCHN: Không đọc được kích thước ảnh — xem tay", size.reason());
    }
}
