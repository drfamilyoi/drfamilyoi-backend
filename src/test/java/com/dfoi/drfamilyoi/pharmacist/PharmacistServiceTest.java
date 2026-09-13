package com.dfoi.drfamilyoi.pharmacist;

import com.dfoi.drfamilyoi.service.PharmacistService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ownsPath is the one piece of logic here that is not a database round trip,
 * and it guards the thing that matters — a caller claiming someone else's
 * uploaded licence on their own application. Everything else is checked by
 * Postgres (the ADMIN role, the one-pending index) and is not worth a mock.
 */
class PharmacistServiceTest {

    static final String ME = "6c8f1d4e-6b2a-4a1e-9f3c-2b7d5e8a1c04";
    static final String SOMEONE_ELSE = "a1b2c3d4-1111-4222-8333-444455556666";

    @Test
    void ownsPathAcceptsAFileInYourOwnFolder() {
        assertTrue(PharmacistService.ownsPath(ME + "/cchn-2019-04412.pdf", ME));
        assertTrue(PharmacistService.ownsPath(ME + "/nested/diploma.png", ME));
    }

    @Test
    void ownsPathRejectsAnotherUserFolder() {
        assertFalse(PharmacistService.ownsPath(SOMEONE_ELSE + "/cchn.pdf", ME));
    }

    @Test
    void ownsPathRejectsTraversalAndAbsolutePaths() {
        assertFalse(PharmacistService.ownsPath(ME + "/../" + SOMEONE_ELSE + "/cchn.pdf", ME));
        assertFalse(PharmacistService.ownsPath("/" + ME + "/cchn.pdf", ME));
    }

    @Test
    void ownsPathRejectsABareUuidPrefixWithNoSeparator() {
        // `<uid>-other/file.pdf` starts with the uuid but is a different folder.
        assertFalse(PharmacistService.ownsPath(ME + "-other/cchn.pdf", ME));
    }

    @Test
    void ownsPathRejectsJunk() {
        for (Object v : new Object[]{null, "", 42, Map.of(), List.of()}) {
            assertFalse(PharmacistService.ownsPath(v, ME), String.valueOf(v));
        }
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
