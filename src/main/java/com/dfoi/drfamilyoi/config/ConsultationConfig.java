package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.consultation.ConsultationEligibility;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import java.util.Arrays;

/**
 * Who may open a consultation (DFOI-51 x DFOI-47). Production asks the database:
 * {@code consultation_covered(p_user)} (migration 067) is true when the user's own
 * active package, or their family host's, includes consultation (GOLD). The dev
 * stub (explicit dev-only profile + consultations.allow-in-dev) skips the database.
 * A failing call propagates; the request service answers it as 503 / 4003.
 */
@Configuration
public class ConsultationConfig {
    @Bean
    @ConditionalOnMissingBean(ConsultationEligibility.class)
    public ConsultationEligibility consultationEligibility(Environment environment,
            @Value("${consultations.allow-in-dev:false}") boolean allowInDev, ConsultationRpc rpc) {
        // Only the explicit dev profile (plus optional local) may activate the temporary stub.
        // dev+prod, default, staging and every unknown deployment profile fail closed.
        var profiles = Arrays.asList(environment.getActiveProfiles());
        boolean devOnly = profiles.contains("dev") && profiles.stream().allMatch(p -> p.equals("dev") || p.equals("local"));
        if (allowInDev && devOnly) return patient -> ConsultationEligibility.Decision.ALLOWED;
        return patient -> {
            var covered = rpc.call("consultation_covered", ConsultationRpc.args("p_user", patient.toString()));
            if (covered == null || !covered.isBoolean())
                throw new IllegalStateException("consultation_covered returned " + covered);
            return covered.asBoolean() ? ConsultationEligibility.Decision.ALLOWED : ConsultationEligibility.Decision.DENIED;
        };
    }
}
