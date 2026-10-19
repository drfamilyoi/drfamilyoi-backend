package com.dfoi.drfamilyoi.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

@Getter
@Setter
@NoArgsConstructor
@JsonInclude(JsonInclude.Include.ALWAYS)
public class ApiResponse {
    private int code;
    private String message;
    private Object data;
    private String timestamp;

    public ApiResponse(int code, String message, Object data, String timestamp) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.timestamp = timestamp;
    }

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    public static ApiResponse of(int code, String message, Object data) {
        return new ApiResponse(code, message, data, ISO.format(Instant.now()));
    }

    public static ApiResponse error(int code, String message) {
        return of(code, message, null);
    }
}
