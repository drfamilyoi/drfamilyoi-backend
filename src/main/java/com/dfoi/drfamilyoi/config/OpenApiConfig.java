package com.dfoi.drfamilyoi.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI drFamilyOiOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Dr.FamilyOi API")
                .version("1.0.0")
                .description("Dr.FamilyOi - API Gateway (Spring Boot 4.0.7)")
        );
    }
}
