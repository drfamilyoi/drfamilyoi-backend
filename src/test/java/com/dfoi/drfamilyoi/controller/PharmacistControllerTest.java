package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.pharmacist.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What UC-15 refuses before any database call. */
@WebMvcTest(PharmacistController.class)
@Import({SecurityConfig.class, PharmacistService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class PharmacistControllerTest {

    static final String ME = "6c8f1d4e-6b2a-4a1e-9f3c-2b7d5e8a1c04";
    static final String SOMEONE_ELSE = "a1b2c3d4-1111-4222-8333-444455556666";
    static final String BANK = "\"bank_name\":\"Vietcombank\",\"bank_account_number\":\"0071000412345\",\"bank_account_name\":\"NGUYEN THI LAN\"";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;

    private String signedIn() {
        when(jwtDecoder.decode("good")).thenReturn(
                Jwt.withTokenValue("good").header("alg", "ES256").subject(ME).claim("aud", "authenticated").build());
        return "Bearer good";
    }

    @Test
    void applyNeedsAToken() throws Exception {
        mvc.perform(post("/pharmacist/apply").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase);
    }

    @Test
    void applyRefusesBadBodiesBeforeTouchingTheDatabase() throws Exception {
        String auth = signedIn();
        for (var c : List.of(
                Map.entry("{}", "bank_name is required"),
                Map.entry("{" + BANK + "}", "license_path must be a file you uploaded"),
                Map.entry("{" + BANK + ",\"license_path\":\"" + SOMEONE_ELSE + "/cchn.pdf\"}",
                        "license_path must be a file you uploaded"),
                Map.entry("{" + BANK + ",\"license_path\":\"" + ME + "/cchn.pdf\",\"diploma_path\":\"/" + ME + "/d.png\"}",
                        "diploma_path must be a file you uploaded"),
                Map.entry("{" + BANK + ",\"license_path\":\"" + ME + "/cchn.pdf\",\"years_experience\":6.5}",
                        "years_experience must be a whole number of years"),
                Map.entry("{" + BANK + ",\"license_path\":\"" + ME + "/cchn.pdf\",\"years_experience\":81}",
                        "years_experience must be a whole number of years"))) {
            mvc.perform(post("/pharmacist/apply").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(c.getKey()))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"" + c.getValue() + "\"}"));
        }
        verifyNoInteractions(supabase);
    }

    @Test
    void reviewRefusesANonUuidId() throws Exception {
        mvc.perform(post("/pharmacist/applications/123/review").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"application id must be a uuid\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void reviewRequiresAJsonBooleanNotALookalike() throws Exception {
        String auth = signedIn();
        for (String body : List.of("{}", "{\"approve\":\"true\"}", "{\"approve\":1}")) {
            mvc.perform(post("/pharmacist/applications/" + ME + "/review").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"approve must be true or false\"}"));
        }
        verifyNoInteractions(supabase);
    }
}
