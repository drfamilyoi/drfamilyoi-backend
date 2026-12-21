package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import com.dfoi.drfamilyoi.exception.HttpError;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AiServiceMemberCheckTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final String ID = "11111111-2222-3333-4444-555555555555";

    @Test
    void noPatientIdChecksTheCaller() {
        assertNull(AiService.patientOf(null));
        assertNull(AiService.patientOf(JSON.readTree("{\"name\": \"Siro\"}")));
    }

    @Test
    void patientIdIsReturnedInCanonicalForm() {
        assertEquals(ID, AiService.patientOf(JSON.readTree("{\"patientId\": \"" + ID.toUpperCase() + "\"}")));
    }

    /** It goes into PostgREST query strings, so anything but a uuid must stop here. */
    @Test
    void anythingElseIsRefused() {
        for (String body : List.of("{\"patientId\": \"x&select=*\"}", "{\"patientId\": null}", "{\"patientId\": 7}")) {
            HttpError e = assertThrows(HttpError.class, () -> AiService.patientOf(JSON.readTree(body)));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        }
    }

    @Test
    void wordingNamesTheMemberNotTheHost() {
        var allergy = new MedicationCheck.Conflict("ALLERGY", "HIGH", List.of("Siro"), "Penicillin", "",
                "⚠ Hồ sơ của bạn ghi dị ứng Penicillin");
        var noMessage = new MedicationCheck.Conflict("INTERACTION", "CAUTION", List.of("A", "B"), null, "", null, "HDSD");
        var out = AiService.forMember(List.of(allergy, noMessage));
        assertEquals("⚠ Hồ sơ của người này ghi dị ứng Penicillin", out.get(0).message());
        assertEquals("HIGH", out.get(0).risk());
        assertNull(out.get(1).message());
        assertEquals("HDSD", out.get(1).source());
    }
}
