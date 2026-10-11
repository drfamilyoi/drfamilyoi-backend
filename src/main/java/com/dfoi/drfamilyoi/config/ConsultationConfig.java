package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.consultation.ConsultationEligibility;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import java.util.Arrays;

@Configuration
public class ConsultationConfig {
    @Bean
    @ConditionalOnMissingBean(ConsultationEligibility.class)
    public ConsultationEligibility consultationEligibility(Environment environment,
            @Value("${consultations.allow-in-dev:false}") boolean allowInDev) {
        // Only the explicit dev profile (plus optional local) may activate the temporary stub.
        // dev+prod, default, staging and every unknown deployment profile fail closed.
        var profiles = Arrays.asList(environment.getActiveProfiles());
        boolean devOnly = profiles.contains("dev") && profiles.stream().allMatch(p -> p.equals("dev") || p.equals("local"));
        return patient -> allowInDev && devOnly ? ConsultationEligibility.Decision.ALLOWED
                : ConsultationEligibility.Decision.UNAVAILABLE;
    }
}
