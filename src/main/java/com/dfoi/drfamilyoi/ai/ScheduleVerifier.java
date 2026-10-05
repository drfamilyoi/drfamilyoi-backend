package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.ScheduleDraft;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The schedule half of not trusting the model (DFOI-46). The model may attach a
 * draft to its answer; code keeps it only when every field is one S19 accepts
 * and an update or delete names a plan the user really has. A dropped draft
 * gets a line saying so, so the reply never promises a form the app will not open.
 */
public final class ScheduleVerifier {

    /** S19's choices, word for word: the app puts these straight into its dropdowns. */
    static final List<String> FORMS =
            List.of("Viên nén", "Viên nang", "Gói bột", "Siro / Dung dịch", "Thuốc tiêm", "Thuốc bôi / nhỏ giọt");
    static final List<String> MEALS =
            List.of("Sau ăn", "Trước ăn", "Trong khi ăn", "Trước khi ngủ", "Không phụ thuộc bữa ăn");
    /** S19's duration presets: any other number shows as 30 in the form but saves raw, so it would not round-trip. */
    static final List<Integer> DURATIONS = List.of(5, 7, 14, 30, 60, 90);
    /** S19 saves "N viên": only a bare 1-20 or "N viên" survives that faithfully ("5 ml", "1/2", "0.5" would not). */
    private static final Pattern DOSE = Pattern.compile("^\\s*([1-9]|1\\d|20)\\s*(viên)?\\s*$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** S19's ceiling on doses per day. */
    static final int MAX_TIMES = 6;
    static final String DROPPED =
            "Mình chưa soạn được lịch nhắc từ yêu cầu này. Bạn có thể tự thêm lịch trong mục Thuốc của tôi.";

    private static final Pattern TIME = Pattern.compile("([01]?\\d|2[0-3]):([0-5]\\d)");

    private ScheduleVerifier() {
    }

    /** The reply with the draft {@code raw} checked and attached, or with a line saying it was dropped. */
    public static AiReply attach(AiReply reply, JsonNode raw, List<CurrentPlan> plans) {
        if (raw == null) return reply;
        List<String> trace = new ArrayList<>(reply.trace());
        try {
            ScheduleDraft d = parse(raw, plans);
            trace.add("schedule " + d.op() + " " + d.name()
                    + (d.alarmTimes() == null ? "" : " " + String.join(", ", d.alarmTimes())));
            return new AiReply(reply.reply(), reply.risk(), reply.citations(), reply.unverified(), reply.actions(),
                    trace, d);
        } catch (IllegalArgumentException e) {
            trace.add("schedule ✗ " + e.getMessage());
            return new AiReply(reply.reply() + "\n\n" + DROPPED, reply.risk(), reply.citations(), reply.unverified(),
                    reply.actions(), trace, null);
        }
    }

    /** @throws IllegalArgumentException naming the first thing S19 could not take */
    static ScheduleDraft parse(JsonNode raw, List<CurrentPlan> plans) {
        String op = raw.path("op").asString("").trim().toLowerCase(Locale.ROOT);
        if (!List.of("create", "update", "delete").contains(op)) throw new IllegalArgumentException("op \"" + op + "\"");

        CurrentPlan plan = null;
        if (!op.equals("create")) {
            String id = raw.path("plan_id").asString("").trim();
            plan = plans.stream().filter(p -> p.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no plan \"" + id + "\""));
        }
        // The assistant does not rename plans: an update or delete always carries the user's own name.
        String name;
        if (plan != null) name = plan.name();
        else {
            name = raw.path("name").asString("").trim();
            if (name.length() > 100) throw new IllegalArgumentException("name over 100 characters");
            if (name.isEmpty()) throw new IllegalArgumentException("no name");
        }
        if (op.equals("delete")) return new ScheduleDraft(op, plan.id(), name, null, null, null, null, null);

        String form = oneOf(raw.path("form").asString(""), FORMS);
        String meal = oneOf(raw.path("meal_timing").asString(""), MEALS);
        String dosage = raw.path("dosage_per_time").asString("").trim();
        // "1 1/2", "1 rưỡi", "2 - 3 viên": S19 would keep only the first number.
        if (dosage.length() > 30 || !DOSE.matcher(dosage).matches() || dosage.contains("rưỡi")) dosage = null;
        Integer days = days(raw.path("duration_days"));
        List<String> times = times(raw.path("alarm_times"));

        if (op.equals("create") && times.isEmpty()) throw new IllegalArgumentException("no times");
        if (op.equals("update") && form == null && meal == null && dosage == null && days == null
                && times.isEmpty()) {
            throw new IllegalArgumentException("nothing to change");
        }
        return new ScheduleDraft(op, plan == null ? null : plan.id(), name, form, dosage,
                times.isEmpty() ? null : times, days, meal);
    }

    /** 7, 7.0 and "7" are all 7; anything that is not a preset is null. */
    private static Integer days(JsonNode d) {
        double v;
        if (d.isNumber()) v = d.asDouble();
        else if (d.isString() && d.asString("").trim().matches("\\d{1,3}")) v = Integer.parseInt(d.asString("").trim());
        else return null;
        return v == Math.rint(v) && DURATIONS.contains((int) v) ? (int) v : null;
    }

    /** "8:00" → "08:00", sorted, no repeats. One bad time drops the draft: never a schedule missing a dose. */
    private static List<String> times(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return List.of();
        if (!node.isArray()) throw new IllegalArgumentException("alarm_times is not a list");
        TreeSet<String> out = new TreeSet<>();
        for (JsonNode t : node) {
            Matcher m = TIME.matcher(t.asString("").trim());
            if (!m.matches()) throw new IllegalArgumentException("time \"" + t.asString("") + "\"");
            out.add("%02d:%s".formatted(Integer.parseInt(m.group(1)), m.group(2)));
        }
        if (out.size() > MAX_TIMES) throw new IllegalArgumentException("over " + MAX_TIMES + " times");
        return List.copyOf(out);
    }

    /** The canonical spelling from {@code options}, ignoring case; null when it is not one of them. */
    private static String oneOf(String value, List<String> options) {
        return options.stream().filter(o -> o.equalsIgnoreCase(value.trim())).findFirst().orElse(null);
    }
}
