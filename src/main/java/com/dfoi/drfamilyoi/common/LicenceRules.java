package com.dfoi.drfamilyoi.common;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Quy tắc dùng chung cho Chứng chỉ hành nghề dược (CCHN).
 *
 * CCHN không có ngày hết hạn: chỉ có ngày cấp (licence_issued_on) và số quyết
 * định cấp, có thể bị thu hồi. Vì vậy không có logic "hết hạn" nào cho CCHN.
 */
public final class LicenceRules {

    private LicenceRules() {
    }

    /** Credential kind của CCHN trong {@code pharmacist_credentials.kind}. */
    public static final String CCHN_KIND = "CCHN";

    /**
     * Số CCHN sau khi bỏ toàn bộ khoảng trắng, không phân biệt hoa thường. Hai dạng:
     * {@code 257/CCHN-D-SYT-TV}, {@code 0897/CCHN-D-BYT-HB} (mẫu mới) và
     * {@code 16/HNA-CCHND} (mẫu cũ). Không hard-code danh sách tỉnh.
     */
    public static final String LICENCE_NUMBER_REGEX =
            "^\\d{1,6}/(CCHN-D-(SYT|BYT)-[A-ZĐ]{1,4}|[A-ZĐ]{2,4}-CCHND)$";

    public static final Pattern LICENCE_NUMBER = Pattern.compile(
            LICENCE_NUMBER_REGEX, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Ngày cấp sớm nhất được chấp nhận (khớp CHECK trong docs/sql/07_licence_issued_on.sql). */
    public static final LocalDate MIN_ISSUED_ON = LocalDate.of(1990, 1, 1);

    public static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Bỏ toàn bộ khoảng trắng và viết hoa; {@code null} giữ nguyên. */
    public static String normalizeLicenceNumber(String raw) {
        if (raw == null) return null;
        return raw.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    public static boolean isValidLicenceNumber(String raw) {
        String s = normalizeLicenceNumber(raw);
        return s != null && !s.isEmpty() && (isTestLicenceNumber(s) || LICENCE_NUMBER.matcher(s).matches());
    }

    /** Số bắt đầu bằng {@code TEST} (vd. TEST-0001): luôn nhận, không kiểm trùng — để QA nộp hồ sơ thử. */
    public static boolean isTestLicenceNumber(String raw) {
        String s = normalizeLicenceNumber(raw);
        return s != null && s.startsWith("TEST") && s.length() > 4;
    }

    /** Số năm tròn kể từ ngày cấp tới {@code today}: cấp 2020 thì năm 2026 khai tối đa 6 năm hành nghề. */
    public static int maxYearsSinceIssued(LocalDate issuedOn, LocalDate today) {
        int years = java.time.Period.between(issuedOn, today).getYears();
        return Math.max(0, years);
    }
}
