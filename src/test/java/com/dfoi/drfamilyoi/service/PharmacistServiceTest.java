package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.exception.HttpError;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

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
    void licenceNumberAcceptsBothCchnFormats() {
        // Mẫu mới (SYT/BYT) và mẫu cũ (<tỉnh>-CCHND).
        assertTrue(PharmacistService.isValidLicenceNumber("257/CCHN-D-SYT-TV"));
        assertTrue(PharmacistService.isValidLicenceNumber("0897/CCHN-D-SYT-HB"));
        assertTrue(PharmacistService.isValidLicenceNumber("12/CCHN-D-BYT-HN"));
        assertTrue(PharmacistService.isValidLicenceNumber("16/HNA-CCHND"));
        assertTrue(PharmacistService.isValidLicenceNumber("1234/ĐNA-CCHND"));
        // Khoảng trắng bị bỏ, không phân biệt hoa thường.
        assertTrue(PharmacistService.isValidLicenceNumber(" 257 / cchn-d-syt-tv "));
        assertTrue(PharmacistService.isValidLicenceNumber("16 / hna - cchnd"));
        assertTrue(PharmacistService.isValidLicenceNumber("1234/đna-cchnd"));
    }

    @Test
    void licenceNumberRefusesOtherShapes() {
        assertFalse(PharmacistService.isValidLicenceNumber("1198"));
        assertFalse(PharmacistService.isValidLicenceNumber("04-1198/HCM-CCHN"));
        assertFalse(PharmacistService.isValidLicenceNumber("1234567/CCHN-D-SYT-TV"));
        assertFalse(PharmacistService.isValidLicenceNumber("257/CCHN-D-SGD-TV"));
        assertFalse(PharmacistService.isValidLicenceNumber("257/CCHN-D-SYT-TVHCM"));
        assertFalse(PharmacistService.isValidLicenceNumber("16/H-CCHND"));
        assertFalse(PharmacistService.isValidLicenceNumber("16/HNA-CCHN"));
        assertFalse(PharmacistService.isValidLicenceNumber(""));
        assertFalse(PharmacistService.isValidLicenceNumber("   "));
        assertFalse(PharmacistService.isValidLicenceNumber(null));
    }

    @Test
    void licenceNumberIsStoredWithoutSpacesInUpperCase() {
        assertEquals("257/CCHN-D-SYT-TV", LicenceRules.normalizeLicenceNumber(" 257 / cchn-d-syt-tv "));
        assertEquals("16/ĐNA-CCHND", LicenceRules.normalizeLicenceNumber("16/đna-cchnd"));
    }

    @Test
    void licenceIssuedOnMustBeAPastDateFrom1990() {
        LocalDate today = LocalDate.of(2026, 11, 9);
        assertEquals(LocalDate.of(2019, 5, 20), PharmacistService.licenceIssuedOn("2019-05-20", today));
        assertEquals(today, PharmacistService.licenceIssuedOn("2026-11-09", today));
        assertEquals(LocalDate.of(1990, 1, 1), PharmacistService.licenceIssuedOn(" 1990-01-01 ", today));

        for (var c : new String[][]{
                {null, "licenceIssuedOn is required (yyyy-MM-dd)"},
                {"  ", "licenceIssuedOn is required (yyyy-MM-dd)"},
                {"20/05/2019", "licenceIssuedOn must be a date in yyyy-MM-dd format"},
                {"2019-02-30", "licenceIssuedOn must be a date in yyyy-MM-dd format"},
                {"2026-11-10", "licenceIssuedOn cannot be in the future"},
                {"1989-12-31", "licenceIssuedOn cannot be before 1990-01-01"}}) {
            HttpError e = assertThrows(HttpError.class, () -> PharmacistService.licenceIssuedOn(c[0], today));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
            assertEquals(c[1], e.getMessage());
        }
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
        // ADMIN is checked in the controller now (app_metadata.role from the access token hook).
        assertEquals(HttpStatus.NOT_FOUND, PharmacistService.classifyReviewError("application not found"));
        assertEquals(HttpStatus.CONFLICT, PharmacistService.classifyReviewError("already reviewed"));
        assertEquals(HttpStatus.CONFLICT, PharmacistService.classifyReviewError("conflict: precheck not passed (FAILED)"));
        // Anything the function did not raise on purpose is our problem, not theirs.
        assertEquals(HttpStatus.BAD_GATEWAY, PharmacistService.classifyReviewError("deadlock detected"));
    }

    @Test
    void approvedPortraitGoesToTheAppsAvatarKey() {
        assertEquals("png", PharmacistService.avatarExt("u1/chan-dung-abc.PNG"));
        assertEquals("jpeg", PharmacistService.avatarExt("u1/chan-dung-abc.jpeg"));
        assertEquals("jpg", PharmacistService.avatarExt("u1/chan-dung-abc.heic"));
        assertEquals("jpg", PharmacistService.avatarExt("u1/chan-dung"));
        assertEquals("https://x.supabase.co/storage/v1/object/public/avatars/u1/avatar.jpg?v=7",
                PharmacistService.avatarUrl("https://x.supabase.co/", "u1", "avatar.jpg", 7));
        // The catch-up leaves a photo in our bucket alone; no photo or a Google photo is replaced.
        assertFalse(PharmacistService.uploadedAvatar(null));
        assertFalse(PharmacistService.uploadedAvatar("https://lh3.googleusercontent.com/a/ACg8oc=s96-c"));
        assertTrue(PharmacistService.uploadedAvatar(PharmacistService.avatarUrl("https://x.supabase.co", "u1", "avatar.png", 1)));
    }
}
