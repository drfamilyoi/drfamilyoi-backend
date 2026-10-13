package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.consultation.ConsultationEligibility.Decision;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ConsultationConfigTest {
    @Test void onlyExplicitDevOptInAllows() {
        var config = new ConsultationConfig();
        for (String[] profiles : new String[][] {{},{"prod"},{"staging"},{"dev","prod"},{"dev","unknown"}}) {
            var env = new MockEnvironment(); env.setActiveProfiles(profiles);
            assertEquals(Decision.UNAVAILABLE,config.consultationEligibility(env,true).check(UUID.randomUUID()));
        }
        var env = new MockEnvironment(); env.setActiveProfiles("dev");
        assertEquals(Decision.UNAVAILABLE,config.consultationEligibility(env,false).check(UUID.randomUUID()));
        assertEquals(Decision.ALLOWED,config.consultationEligibility(env,true).check(UUID.randomUUID()));
    }
}
