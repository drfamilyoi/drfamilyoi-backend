package com.dfoi.drfamilyoi;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.call.ZegoRecordingProperties;
import com.dfoi.drfamilyoi.jobs.JobsProperties;
import com.dfoi.drfamilyoi.payment.PaymentProperties;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({
        SupabaseProperties.class,
        PaymentProperties.class,
        AiProperties.class,
        JobsProperties.class,
        ZegoProperties.class,
        ZegoRecordingProperties.class})
public class DrfamilyoiBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(DrfamilyoiBackendApplication.class, args);
    }

}
