package com.dfoi.drfamilyoi.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    private static final String BEARER = "supabase-jwt";

    @Bean
    public OpenAPI drFamilyOiOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Dr.FamilyOi API")
                        .version("1.0.0")
                        .description("BFF beside Supabase. Paste a Supabase access token into Authorize; "
                                + "the webhook and cron endpoints use their own credentials instead."))
                // The Authorize button: one bearer scheme, applied to every operation
                // by default. The unauthenticated routes still work without it.
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
