package com.dfoi.drfamilyoi.config;

import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.Resource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;

/** One-line KEY=value secrets without Java-properties backslash unescaping. */
public class EnvPropertySourceLoader implements PropertySourceLoader {
    @Override
    public String[] getFileExtensions() { return new String[]{"env"}; }

    @Override
    public List<PropertySource<?>> load(String name, Resource resource) throws IOException {
        var values = new LinkedHashMap<String, Object>();
        try (var reader = new BufferedReader(new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int number = 0;
            while ((line = reader.readLine()) != null) {
                number++;
                if (number == 1 && line.startsWith("\uFEFF")) line = line.substring(1);
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("export ")) line = line.substring(7).stripLeading();
                int separator = line.indexOf('=');
                if (separator <= 0) throw new IOException("Invalid env setting at line " + number);
                String key = line.substring(0, separator).strip();
                if (!key.matches("[A-Za-z_][A-Za-z0-9_]*"))
                    throw new IOException("Invalid env key at line " + number);
                String value = line.substring(separator + 1).strip();
                if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'"))))
                    value = value.substring(1, value.length() - 1);
                values.put(key, value);
            }
        }
        return List.of(new MapPropertySource(name, values));
    }
}
