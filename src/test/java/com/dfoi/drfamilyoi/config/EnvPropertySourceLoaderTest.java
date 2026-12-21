package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.jobs.JobsProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EnvPropertySourceLoaderTest {
    @TempDir Path directory;
    private final String json = "{\"project_id\":\"test-only\",\"private_key\":\"line1\\nline2\\n\"}";

    @Test void preservesJsonPemUnicodeAndLiteralBackslashes() throws Exception {
        String input = "\uFEFF# ignored\nFCM_SERVICE_ACCOUNT_JSON=" + json
                + "\nexport TEST_PATH=C:\\test\\file\nTEST_QUOTED='a=b#c'\nTEST_NAME=Tiếng Việt\nTEST_EMPTY=\n";
        var source = new EnvPropertySourceLoader().load("test", new ByteArrayResource(input.getBytes(StandardCharsets.UTF_8))).getFirst();
        assertEquals(json, source.getProperty("FCM_SERVICE_ACCOUNT_JSON"));
        assertEquals("line1\nline2\n", new ObjectMapper().readTree(json).path("private_key").asString());
        assertEquals("C:\\test\\file", source.getProperty("TEST_PATH"));
        assertEquals("a=b#c", source.getProperty("TEST_QUOTED"));
        assertEquals("Tiếng Việt", source.getProperty("TEST_NAME"));
        assertEquals("", source.getProperty("TEST_EMPTY"));
    }

    @Test void bootImportsLiteralEnvAndBindsFirebaseJsonWithoutReadingDeveloperEnv() throws Exception {
        var environment = configured(Map.of());
        var jobs = Binder.get(environment).bind("jobs", JobsProperties.class).get();
        assertEquals(json, jobs.fcmServiceAccountJson());
        assertDoesNotThrow(() -> new ObjectMapper().readTree(jobs.fcmServiceAccountJson()));
    }

    @Test void realEnvironmentTakesPrecedenceOverFile() throws Exception {
        var environment = configured(Map.of("FCM_SERVICE_ACCOUNT_JSON", "environment-wins"));
        assertEquals("environment-wins", environment.getProperty("jobs.fcm-service-account-json"));
    }

    private StandardEnvironment configured(Map<String, Object> overrides) throws Exception {
        Files.writeString(directory.resolve(".env"), "FCM_SERVICE_ACCOUNT_JSON=" + json + "\n");
        Path config = directory.resolve("application.yaml");
        Files.writeString(config, "spring.config.import: '" + directory.resolve(".env").toUri() + "[.env]'\n"
                + "jobs.fcm-service-account-json: ${FCM_SERVICE_ACCOUNT_JSON:}\n");
        var environment = new StandardEnvironment();
        environment.getPropertySources().replace("systemEnvironment", new MapPropertySource("systemEnvironment", overrides));
        environment.getPropertySources().addFirst(new MapPropertySource("isolated-config", Map.of("spring.config.location", config.toUri().toString())));
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment;
    }

    @Test void malformedLinesFailWithoutEchoingValues() {
        var failure = assertThrows(java.io.IOException.class, () -> new EnvPropertySourceLoader().load("test",
                new ByteArrayResource("not-a-setting secret-value".getBytes(StandardCharsets.UTF_8))));
        assertFalse(failure.getMessage().contains("secret-value"));
    }
}
