package com.dfoi.drfamilyoi.consultation;

public class ConsultationFailure extends RuntimeException {
    private final int code;
    private final int status;
    private final Object data;
    public ConsultationFailure(int status, int code, String message) {
        this(status, code, message, null);
    }
    public ConsultationFailure(int status, int code, String message, Object data) {
        super(message); this.status = status; this.code = code; this.data = data;
    }
    public int code() { return code; }
    public int status() { return status; }
    public Object data() { return data; }
}
