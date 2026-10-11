package com.dfoi.drfamilyoi.consultation;

public class ConsultationFailure extends RuntimeException {
    private final int code;
    private final int status;
    public ConsultationFailure(int status, int code, String message) {
        super(message); this.status = status; this.code = code;
    }
    public int code() { return code; }
    public int status() { return status; }
}
