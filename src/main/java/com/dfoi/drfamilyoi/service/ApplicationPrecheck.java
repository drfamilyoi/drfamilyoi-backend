package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * DFOI-336: the pre-check rules, no IO. {@link ApplicationPrecheckService} downloads the files and asks Gemini;
 * this decides each check. NEEDS_REVIEW = the machine cannot tell (unreadable field, old 9-digit CMND, another
 * wording of the issuer, OCR down): the Admin may approve after ticking that they looked (migration 118).
 */
public final class ApplicationPrecheck {

    private ApplicationPrecheck() {
    }

    public static final String PASSED = "PASSED";
    public static final String NEEDS_REVIEW = "NEEDS_REVIEW";
    public static final String FAILED = "FAILED";

    /** = file_size_limit of the pharmacist-docs bucket (013). */
    static final long MAX_BYTES = 5L * 1024 * 1024;
    // ponytail: the ticket leaves the minimum resolution "to be agreed"; 600 px on the short side, change here.
    static final int MIN_SHORT_SIDE_PX = 600;

    /** One row of the Admin's checklist. {@code entered}/{@code extracted}: the two values compared, when any. */
    public record Check(String key, String label, String status, String reason, String entered, String extracted) {
    }

    /** A stored file as downloaded; {@code bytes == null} = not in Storage. */
    public record StoredFile(String label, String path, byte[] bytes) {
    }

    /** What the applicant typed. {@code issuedOn} is null on applications from before DFOI-384 (year only). */
    public record Entered(String certificateName, String licenceNumber, String issuer, LocalDate issuedOn,
                          Integer licenceYear) {
    }

    /** Read off the CCHN; "" = not legible. Dates {@code yyyy-MM-dd}. */
    public record CchnText(boolean isLicence, String issuer, String licenceNumber, String fullName, String dateOfBirth,
                           String idNumber, String issuedOn, String degree, String scope) {
    }

    /** Read off the front of the CCCD; "" = not legible. */
    public record IdText(boolean isIdCard, String idNumber, String fullName, String dateOfBirth) {
    }

    public static String overall(List<Check> checks) {
        if (checks.stream().anyMatch(c -> FAILED.equals(c.status()))) return FAILED;
        if (checks.stream().anyMatch(c -> NEEDS_REVIEW.equals(c.status()))) return NEEDS_REVIEW;
        return PASSED;
    }

    /** CCHN 1, CCCD front + back, portrait 1. Extra certificates are optional. */
    static Check count(String certificatePath, List<String> idPaths, String portraitPath) {
        int ids = idPaths == null ? 0 : (int) idPaths.stream().filter(p -> !blank(p)).count();
        List<String> missing = new ArrayList<>();
        if (blank(certificatePath)) missing.add("CCHN");
        if (ids == 0) missing.add("CCCD mặt trước và mặt sau");
        else if (ids == 1) missing.add("CCCD mặt sau");
        if (blank(portraitPath)) missing.add("ảnh chân dung");
        String counted = (blank(certificatePath) ? 0 : 1) + " CCHN, " + ids + " CCCD, "
                + (blank(portraitPath) ? 0 : 1) + " chân dung";
        return missing.isEmpty()
                ? new Check("count", "Số tệp", PASSED, null, counted, null)
                : new Check("count", "Số tệp", FAILED, "Thiếu " + String.join(", ", missing), counted, null);
    }

    /** Magic bytes are a JPG/PNG/WEBP/PDF and agree with the extension the file was stored under. */
    static Check format(List<StoredFile> files) {
        List<String> bad = new ArrayList<>();
        for (StoredFile f : files) {
            if (f.bytes() == null) {
                bad.add(f.label() + ": không tìm thấy tệp");
                continue;
            }
            String sniffed = PharmacistService.sniff(f.bytes());
            String ext = extension(f.path());
            if (sniffed == null) bad.add(f.label() + ": không phải JPG, PNG, WEBP hoặc PDF");
            else if (!sniffed.equals(ext)) {
                bad.add(f.label() + ": đuôi ." + ext + " nhưng nội dung là " + sniffed.toUpperCase(Locale.ROOT));
            }
        }
        return bad.isEmpty()
                ? new Check("format", "Định dạng", PASSED, null, null, null)
                : new Check("format", "Định dạng", FAILED, String.join("; ", bad), null, null);
    }

    /** At most {@link #MAX_BYTES}; JPG/PNG photos at least {@link #MIN_SHORT_SIDE_PX} on the short side. */
    static Check size(List<StoredFile> files) {
        List<String> bad = new ArrayList<>();
        List<String> review = new ArrayList<>();
        for (StoredFile f : files) {
            if (f.bytes() == null) continue; // reported by format
            if (f.bytes().length > MAX_BYTES) {
                bad.add(f.label() + ": " + String.format(Locale.forLanguageTag("vi"), "%.1f", f.bytes().length / 1048576.0)
                        + " MB, tối đa 5 MB");
                continue;
            }
            int[] wh = dimensions(f.bytes());
            if (wh != null && Math.min(wh[0], wh[1]) < MIN_SHORT_SIDE_PX) {
                bad.add(f.label() + ": ảnh " + wh[0] + "×" + wh[1] + " px, quá nhỏ để đọc");
            } else if (wh == null) {
                String type = PharmacistService.sniff(f.bytes());
                // ImageIO reads JPG/PNG only; failing on those can be a valid but unusual file, so a human looks.
                if ("jpg".equals(type) || "png".equals(type)) {
                    review.add(f.label() + ": Không đọc được kích thước ảnh — xem tay");
                }
            }
        }
        String label = "Dung lượng & độ phân giải";
        if (!bad.isEmpty()) return new Check("size", label, FAILED, String.join("; ", bad), null, null);
        if (!review.isEmpty()) return new Check("size", label, NEEDS_REVIEW, String.join("; ", review), null, null);
        return new Check("size", label, PASSED, null, null, null);
    }

    /** The typed number must be in the CCHN format; a read number that is not is a misread, so a human looks. */
    static Check licenceFormat(String entered, CchnText ocr) {
        String read = ocr == null ? null : ocr.licenceNumber();
        String label = "Định dạng số CCHN";
        if (!LicenceRules.isValidLicenceNumber(entered)) {
            return new Check("licenceFormat", label, FAILED,
                    "Số CCHN đã nhập không đúng mẫu (vd 257/CCHN-D-SYT-TV hoặc 16/HNA-CCHND)", entered, read);
        }
        if (!blank(read) && !LicenceRules.isValidLicenceNumber(read)) {
            return new Check("licenceFormat", label, NEEDS_REVIEW,
                    "Số đọc được trên CCHN không đúng mẫu — đối chiếu tay", entered, read);
        }
        return new Check("licenceFormat", label, PASSED, null, entered, read);
    }

    /** OCR content match. {@code cchn == null}: OCR did not run — one NEEDS_REVIEW row, nothing fails on it. */
    static List<Check> content(Entered e, CchnText cchn, IdText id) {
        List<Check> out = new ArrayList<>();
        if (cchn == null) {
            out.add(new Check("ocr", "Đọc tự động", NEEDS_REVIEW,
                    "Chưa đọc được nội dung tệp (OCR lỗi hoặc chưa cấu hình) — đối chiếu tay hoặc chạy lại", null, null));
            return out;
        }
        if (!cchn.isLicence()) {
            out.add(new Check("cchnDocument", "Tệp CCHN", FAILED,
                    "Tệp CCHN không giống chứng chỉ hành nghề dược", null, null));
            return out;
        }
        out.add(licenceNumber(e.licenceNumber(), cchn.licenceNumber()));
        out.add(issuer(e.issuer(), cchn.issuer()));
        out.add(issuedOn(e, cchn.issuedOn()));
        out.add(name("nameOnCchn", "Họ tên trên CCHN", e.certificateName(), cchn.fullName()));
        if (id == null || !id.isIdCard()) {
            out.add(new Check("idDocument", "Tệp CCCD", FAILED,
                    "Không ảnh CCCD nào đọc được như căn cước công dân", null, null));
            return out;
        }
        out.add(name("nameOnId", "Họ tên trên CCCD", e.certificateName(), id.fullName()));
        out.add(dateOfBirth(cchn.dateOfBirth(), id.dateOfBirth()));
        out.add(idNumber(cchn.idNumber(), id.idNumber()));
        return out;
    }

    /** A read number off the card that is not in the CCHN format is a misread: NEEDS_REVIEW, never a hard fail. */
    private static Check licenceNumber(String entered, String read) {
        String label = "Số CCHN";
        if (!blank(read) && !LicenceRules.isValidLicenceNumber(read)) {
            return new Check("licenceNumber", label, NEEDS_REVIEW,
                    "Số đọc được trên CCHN không đúng mẫu — đối chiếu tay", entered, read);
        }
        String a = LicenceRules.normalizeLicenceNumber(entered);
        String b = LicenceRules.normalizeLicenceNumber(read);
        if (blank(a) || blank(b)) return new Check("licenceNumber", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
        // OCR often drops the bar of Đ: compare it as D.
        return a.replace('Đ', 'D').equals(b.replace('Đ', 'D'))
                ? new Check("licenceNumber", label, PASSED, null, entered, read)
                : new Check("licenceNumber", label, FAILED, "Không khớp", entered, read);
    }

    private static Check dateOfBirth(String onCchn, String onCard) {
        String label = "Ngày sinh (CCHN ↔ CCCD)";
        LocalDate a = parseDate(onCchn);
        LocalDate b = parseDate(onCard);
        if (a == null || b == null) return new Check("dateOfBirth", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", onCchn, onCard);
        return a.equals(b)
                ? new Check("dateOfBirth", label, PASSED, null, onCchn, onCard)
                : new Check("dateOfBirth", label, FAILED, "Không khớp", onCchn, onCard);
    }

    private static Check same(String key, String label, String entered, String read) {
        if (blank(entered) || blank(read)) return new Check(key, label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
        return entered.equals(read)
                ? new Check(key, label, PASSED, null, entered, read)
                : new Check(key, label, FAILED, "Không khớp", entered, read);
    }

    /** "SỞ Y TẾ THÀNH PHỐ ĐÀ NẴNG" and "Sở Y tế Đà Nẵng" are the same office; anything else is for a human. */
    private static Check issuer(String entered, String read) {
        String label = "Nơi cấp";
        if (blank(entered) || blank(read)) return new Check("issuer", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
        return issuerKey(entered).equals(issuerKey(read))
                ? new Check("issuer", label, PASSED, null, entered, read)
                : new Check("issuer", label, NEEDS_REVIEW, "Tên nơi cấp khác — đối chiếu tay", entered, read);
    }

    static String issuerKey(String s) {
        return PharmacistService.normalizeName(s).replaceAll("\\b(TINH|THANH PHO|TP)\\b", " ").trim().replaceAll("\\s+", " ");
    }

    private static Check issuedOn(Entered e, String read) {
        String label = "Ngày cấp CCHN";
        LocalDate date = parseDate(read);
        if (e.issuedOn() != null) {
            String entered = e.issuedOn().toString();
            if (date == null) return new Check("issuedOn", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
            return date.equals(e.issuedOn())
                    ? new Check("issuedOn", label, PASSED, null, entered, read)
                    : new Check("issuedOn", label, FAILED, "Ngày cấp không khớp", entered, read);
        }
        // Before DFOI-384 the app asked for the year only.
        String entered = e.licenceYear() == null ? null : String.valueOf(e.licenceYear());
        if (date == null || e.licenceYear() == null) {
            return new Check("issuedOn", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
        }
        return date.getYear() == e.licenceYear()
                ? new Check("issuedOn", label, PASSED, null, entered, read)
                : new Check("issuedOn", label, FAILED, "Năm cấp không khớp", entered, read);
    }

    private static Check name(String key, String label, String entered, String read) {
        if (blank(read)) return new Check(key, label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", entered, read);
        return PharmacistService.namesMatch(read, entered)
                ? new Check(key, label, PASSED, null, entered, read)
                : new Check(key, label, FAILED, "Họ tên không khớp", entered, read);
    }

    private static Check idNumber(String onCchn, String onCard) {
        String label = "Số CCCD (CCHN ↔ CCCD)";
        String a = onCchn == null ? "" : onCchn.replaceAll("\\D", "");
        String b = onCard == null ? "" : onCard.replaceAll("\\D", "");
        if (a.isEmpty() || b.isEmpty()) return new Check("idNumber", label, NEEDS_REVIEW, "Không đọc được — đối chiếu tay", a, b);
        if (a.length() == 9) return new Check("idNumber", label, NEEDS_REVIEW, "CCHN ghi CMND 9 số cũ — đối chiếu tay", a, b);
        return a.equals(b)
                ? new Check("idNumber", label, PASSED, null, a, b)
                : new Check("idNumber", label, FAILED, "Số giấy tờ không khớp", a, b);
    }

    /** Width and height from the header only; null for formats ImageIO cannot read (WEBP, PDF). */
    static int[] dimensions(byte[] bytes) {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader r = readers.next();
            try {
                r.setInput(in);
                return new int[]{r.getWidth(0), r.getHeight(0)};
            } finally {
                r.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE, DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT), DateTimeFormatter.ofPattern("uuuu-M-d").withResolverStyle(ResolverStyle.STRICT));

    private static LocalDate parseDate(String s) {
        if (blank(s)) return null;
        for (DateTimeFormatter f : DATE_FORMATS) {
            try {
                return LocalDate.parse(s.trim(), f);
            } catch (DateTimeParseException e) {
                // try the next layout
            }
        }
        return null;
    }

    private static String extension(String path) {
        int dot = path == null ? -1 : path.lastIndexOf('.');
        String ext = dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.equals("jpeg") ? "jpg" : ext;
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
