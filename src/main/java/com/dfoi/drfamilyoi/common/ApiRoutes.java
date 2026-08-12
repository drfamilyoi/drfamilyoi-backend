package com.dfoi.drfamilyoi.common;

public final class ApiRoutes {
    private static final String API_BASE = "/api/v1";

    // Auth & Users
    public static final String AUTH_API = API_BASE + "/auth";
    public static final String USER_API = API_BASE + "/users";

    // Health & Family
    public static final String HEALTH_API = API_BASE + "/health-profiles";
    public static final String FAMILY_API = API_BASE + "/family-relationships";

    // Telehealth & Chat
    public static final String CONSULT_API = API_BASE + "/consultations";
    public static final String CHAT_API = API_BASE + "/chat-messages";

}
