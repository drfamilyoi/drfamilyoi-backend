package com.dfoi.drfamilyoi;

import com.dfoi.drfamilyoi.payment.PaymentProperties;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({SupabaseProperties.class, PaymentProperties.class})
public class DrfamilyoiBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(DrfamilyoiBackendApplication.class, args);
    }

}
