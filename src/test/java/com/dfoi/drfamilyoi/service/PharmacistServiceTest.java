package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pure rules behind DFOI-169/170. BR-14 uses the exact cases of the app's
 * test/rules_test.dart: the client checks it for instant feedback, this is the
 * enforcement point, and the two must agree on every name.
 */
class PharmacistServiceTest {

    @Test
    void br14MatchesTheAppsCases() {
        assertTrue(PharmacistService.namesMatch("TRAN MINH KHOA", "Trần Minh Khoa"));
        assertTrue(PharmacistService.namesMatch("TRAN MINH KHOA", "DS. Trần Minh Khoa"));
        assertTrue(PharmacistService.namesMatch("  tran   minh  khoa ", "Trần Minh Khoa"));
        assertFalse(PharmacistService.namesMatch("NGUYEN VAN A", "Trần Minh Khoa"));
        assertFalse(PharmacistService.namesMatch("TRAN KHOA", "Trần Minh Khoa"));
        assertFalse(PharmacistService.namesMatch("", ""));
        assertFalse(PharmacistService.namesMatch("   ", "Trần Minh Khoa"));
        assertFalse(PharmacistService.namesMatch(null, "Trần Minh Khoa"));
        assertEquals("DO VAN ANH KHOA", PharmacistService.normalizeName("Đỗ Văn Anh Khoa"));
    }

    @Test
    void br14AcceptsDecomposedUnicode() {
        // Some keyboards send "ầ" as a + combining marks; NFC first so it still folds.
        String decomposed = java.text.Normalizer.normalize("Trần Minh Khoa", java.text.Normalizer.Form.NFD);
        assertTrue(PharmacistService.namesMatch("TRAN MINH KHOA", decomposed));
    }

    @Test
    void licenceNumberUsesTheAppsPattern() {
        assertTrue(PharmacistService.isValidLicenceNumber("04-1198/HCM-CCHN"));
        assertTrue(PharmacistService.isValidLicenceNumber(" 0412 - 001198 / Hà Nội "
                .replace("Hà Nội", "HaNoi")));
        assertTrue(PharmacistService.isValidLicenceNumber("04-1198/hcm"));
        assertFalse(PharmacistService.isValidLicenceNumber("1198"));
        assertFalse(PharmacistService.isValidLicenceNumber(""));
        assertFalse(PharmacistService.isValidLicenceNumber(null));
    }

    @Test
    void statusFollowsTheAppsPrecedence() {
        assertEquals("SUSPENDED", PharmacistService.status("PHARMACIST", true, "APPROVED"));
        assertEquals("APPROVED", PharmacistService.status("PHARMACIST", false, null));
        assertEquals("PENDING", PharmacistService.status("PATIENT", false, "PENDING"));
        assertEquals("REJECTED", PharmacistService.status("PATIENT", false, "REJECTED"));
        assertEquals("NONE", PharmacistService.status("PATIENT", false, null));
        // An APPROVED application whose role flip never happened is not a pharmacist.
        assertEquals("NONE", PharmacistService.status("PATIENT", false, "APPROVED"));
        // suspended only means something for a pharmacist.
        assertEquals("NONE", PharmacistService.status("PATIENT", true, null));
    }

    @Test
    void gateLetsOnlyApprovedThrough() {
        PharmacistService.gate("APPROVED");
        for (var c : new String[][]{{"PENDING", "Pending approval"}, {"SUSPENDED", "Suspended"},
                {"REJECTED", "Not a pharmacist"}, {"NONE", "Not a pharmacist"}}) {
            HttpError e = assertThrows(HttpError.class, () -> PharmacistService.gate(c[0]));
            assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
            assertEquals(c[1], e.getMessage());
        }
    }

    @Test
    void filesAreRecognisedByContentNotName() {
        assertEquals("jpg", PharmacistService.sniff(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00}));
        assertEquals("png", PharmacistService.sniff(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D}));
        assertEquals("webp", PharmacistService.sniff("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("pdf", PharmacistService.sniff("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
        assertNull(PharmacistService.sniff("GIF89a".getBytes(StandardCharsets.US_ASCII)));
        assertNull(PharmacistService.sniff(new byte[0]));
        assertNull(PharmacistService.sniff(null));
    }

    @Test
    void reviewErrorsMapToTheRightStatus() {
        assertEquals(HttpStatus.FORBIDDEN, PharmacistService.classifyReviewError("not an admin"));
        assertEquals(HttpStatus.NOT_FOUND, PharmacistService.classifyReviewError("application not found"));
        assertEquals(HttpStatus.CONFLICT, PharmacistService.classifyReviewError("already reviewed"));
        // Anything the function did not raise on purpose is our problem, not theirs.
        assertEquals(HttpStatus.BAD_GATEWAY, PharmacistService.classifyReviewError("deadlock detected"));
    }
}
