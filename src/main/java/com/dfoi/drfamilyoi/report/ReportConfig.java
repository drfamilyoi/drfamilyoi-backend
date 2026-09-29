package com.dfoi.drfamilyoi.report;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@Configuration
@EnableScheduling
class ReportConfig {

    @Bean
    Clock reportClock() {
        return Clock.systemUTC();
    }
}
