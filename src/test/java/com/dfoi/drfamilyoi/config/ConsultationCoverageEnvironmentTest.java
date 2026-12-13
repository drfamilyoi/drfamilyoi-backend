package com.dfoi.drfamilyoi.config;

import me.paulschwarz.springdotenv.DotenvPropertySource;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsultationCoverageEnvironmentTest {
    @Test void dotenvUsesCredentialFreeTestResource() {
        var environment = new MockEnvironment();
        environment.getPropertySources().addLast(new org.springframework.core.env.MapPropertySource("systemEnvironment",java.util.Map.of()));
        DotenvPropertySource.addToEnvironment(environment);
        assertEquals("classpath-only",environment.getProperty("DFOI_ISOLATED_TEST_ENV"));
    }
}
