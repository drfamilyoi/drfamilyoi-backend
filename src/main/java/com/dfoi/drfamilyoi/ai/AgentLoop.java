package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.request.ChatMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The half of the harness that controls the model. At most {@link #MAX_CALLS}
 * Gemini calls per question, and the model can only act by calling a function:
 * the first call may only look drugs up and the last may only answer, so every
 * answer comes after a lookup and the loop always ends. Foods (find_foods) can
 * be looked up from the second call on.
 */
public final class AgentLoop {

    static final int MAX_CALLS = 3;
    /** Names the model may send in one find_drugs or find_foods call; the rest are dropped. */
    public static final int MAX_NAMES = 10;
    /** find_lifestyle topic → the food_tags tag of 087. */
    static final Map<String, String> LIFESTYLE = Map.of("TAP_LUYEN", "tap_luyen", "LAI_XE", "lai_xe",
            "GIAC_NGU", "giac_ngu", "NANG", "nang", "HUT_THUOC", "hut_thuoc");

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    /** Function declarations in Gemini's REST shape. */
    static final JsonNode TOOLS = JSON.readTree("""
            [{"functionDeclarations": [
              {"name": "find_drugs",
               "description": "Tra thuốc trong dữ liệu DrFamilyOi (chuyên luận dược thư và danh mục thuốc đăng ký). Nhận tên biệt dược hoặc hoạt chất, gõ sai chính tả vẫn tìm được. Chỉ gửi tên thuốc, không gửi tên món ăn; câu hỏi không có thuốc nào thì gửi names rỗng.",
               "parameters": {"type": "object",
                 "properties": {"names": {"type": "array", "items": {"type": "string"},
                   "description": "Mỗi phần tử là đúng một tên thuốc, không kèm chữ nào khác"}},
                 "required": ["names"]}},
              {"name": "find_foods",
               "description": "Tra thực phẩm, đồ uống trong dữ liệu DrFamilyOi (Viện Dinh dưỡng Quốc gia, bổ sung USDA): kali, natri, calci, vitamin K, chất béo, chất xơ trên 100 g, nhóm tương tác thuốc–thực phẩm (tags) và câu trích nguồn (citation). Nhận tên món tiếng Việt hoặc tiếng Anh.",
               "parameters": {"type": "object",
                 "properties": {"names": {"type": "array", "items": {"type": "string"},
                   "description": "Mỗi phần tử là đúng một tên món, không kèm chữ nào khác"}},
                 "required": ["names"]}},
              {"name": "find_lifestyle",
               "description": "Gọi khi người dùng hỏi thuốc có ảnh hưởng gì tới một sinh hoạt: tập thể dục, lái xe, giấc ngủ, ra nắng, hút thuốc. Rượu bia, cà phê là thực phẩm: dùng find_foods. Chỉ nêu chủ đề; hệ thống tự đối chiếu với thuốc đã tra.",
               "parameters": {"type": "object",
                 "properties": {"topics": {"type": "array",
                   "items": {"type": "string", "enum": ["TAP_LUYEN", "LAI_XE", "GIAC_NGU", "NANG", "HUT_THUOC"]}}},
                 "required": ["topics"]}},
              {"name": "answer",
               "description": "Gửi câu trả lời cuối cùng cho người dùng.",
               "parameters": {"type": "object",
                 "properties": {
                   "text": {"type": "string", "description": "Câu trả lời bằng tiếng Việt"},
                   "risk": {"type": "string", "enum": ["NONE", "CAUTION", "HIGH"]},
                   "schedule": {"type": "object",
                     "description": "Chỉ điền khi người dùng tự yêu cầu tạo, sửa hoặc xoá lịch nhắc uống thuốc và đã đủ thông tin (tạo mới phải có giờ uống do người dùng nói, không tự đoán giờ). Không cần hỏi xác nhận lại: app mở form để người dùng kiểm tra rồi tự lưu.",
                     "properties": {
                       "op": {"type": "string", "enum": ["create", "update", "delete"]},
                       "plan_id": {"type": "string", "description": "Mã lịch trong danh sách thuốc đang dùng; bắt buộc khi sửa hoặc xoá"},
                       "name": {"type": "string", "description": "Tên thuốc"},
                       "form": {"type": "string", "enum": ["Viên nén", "Viên nang", "Gói bột", "Siro / Dung dịch", "Thuốc tiêm", "Thuốc bôi / nhỏ giọt"]},
                       "dosage_per_time": {"type": "string", "description": "Liều mỗi lần, ví dụ: 1 viên"},
                       "alarm_times": {"type": "array", "items": {"type": "string"}, "description": "Giờ uống, dạng HH:mm. Khi sửa: toàn bộ giờ uống sau khi sửa, không chỉ giờ thay đổi"},
                       "duration_days": {"type": "integer", "description": "Số ngày uống (1–365), chỉ khi người dùng nói rõ; không nói thì bỏ trống, không tự đoán"},
                       "meal_timing": {"type": "string", "enum": ["Sau ăn", "Trước ăn", "Trong khi ăn", "Trước khi ngủ", "Không phụ thuộc bữa ăn"]}},
                     "required": ["op"]}},
                 "required": ["text", "risk"]}}
            ]}]
            """);

    /**
     * @param lookups   every item find_drugs returned this turn, in order
     * @param addedMeds the current meds code added to the first lookup that the model never asked for
     * @param schedule  the answer's raw schedule draft, unchecked ({@link ScheduleVerifier} decides); null when none
     * @param foods     every item find_foods returned this turn, in order
     * @param lifestyle 087 tags of the lifestyle topics asked about this turn
     */
    public record Result(String text, String risk, List<JsonNode> lookups, List<String> trace, List<String> addedMeds,
                         JsonNode schedule, List<JsonNode> foods, List<String> lifestyle) {
    }

    private AgentLoop() {
    }

    /**
     * @param currentMeds names from medication_plans. Code adds them to the first
     *                    lookup, so the conflict net sees them whether or not the
     *                    model thought to ask.
     * @param findDrugs   the RPC, run with the caller's own token
     * @throws RuntimeException on any provider or lookup failure — the caller answers 502
     */
    public static Result run(GeminiClient gemini, String system, List<ChatMessage> messages,
                             List<String> currentMeds, Function<List<String>, JsonNode> findDrugs) {
        return run(gemini, system, messages, currentMeds, findDrugs, names -> JSON.createArrayNode());
    }

    /** @param findFoods the find_foods RPC (migration 032), run with the caller's own token */
    public static Result run(GeminiClient gemini, String system, List<ChatMessage> messages,
                             List<String> currentMeds, Function<List<String>, JsonNode> findDrugs,
                             Function<List<String>, JsonNode> findFoods) {
        List<JsonNode> contents = new ArrayList<>();
        for (ChatMessage m : messages) {
            ObjectNode turn = JSON.createObjectNode().put("role", m.role().equals("assistant") ? "model" : "user");
            turn.putArray("parts").addObject().put("text", m.content());
            contents.add(turn);
        }
        List<JsonNode> lookups = new ArrayList<>();
        List<JsonNode> foods = new ArrayList<>();
        List<String> lifestyle = new ArrayList<>();
        List<String> trace = new ArrayList<>();
        Set<String> modelAsked = new HashSet<>();

        for (int call = 1; call <= MAX_CALLS; call++) {
            JsonNode content = gemini.generate(system, contents, TOOLS, allowed(call));
            // Verbatim, never rebuilt: thinking models attach a thoughtSignature that
            // has to come back unchanged on the next call.
            contents.add(content);

            List<JsonNode> calls = new ArrayList<>();
            for (JsonNode part : content.path("parts")) {
                if (part.path("functionCall").isObject()) calls.add(part.path("functionCall"));
            }
            if (calls.isEmpty()) throw new IllegalStateException("gemini called no function: " + content);
            // Gemini's allowedFunctionNames is a request, not a guarantee.
            for (JsonNode fc : calls) {
                String name = fc.path("name").asString("");
                if (!allowed(call).contains(name)) throw new IllegalStateException("call " + call + " may not call " + name);
            }
            for (JsonNode fc : calls) {
                if ("answer".equals(fc.path("name").asString(""))) return answer(fc.path("args"), lookups, trace,
                        currentMeds.stream().filter(m -> !modelAsked.contains(m)).toList(), foods, lifestyle);
            }

            ObjectNode results = JSON.createObjectNode().put("role", "user");
            ArrayNode parts = results.putArray("parts");
            for (int i = 0; i < calls.size(); i++) {
                JsonNode fc = calls.get(i);
                String name = fc.path("name").asString("");
                if (!"find_drugs".equals(name) && !"find_foods".equals(name) && !"find_lifestyle".equals(name)) {
                    throw new IllegalStateException("unexpected function " + name);
                }
                if ("find_lifestyle".equals(name)) {
                    ArrayNode found = JSON.createArrayNode();
                    for (JsonNode t : fc.path("args").path("topics")) {
                        String tag = LIFESTYLE.get(t.asString(""));
                        if (tag != null && !lifestyle.contains(tag)) {
                            lifestyle.add(tag);
                            found.addObject().put("topic", t.asString("")).put("tag", tag);
                        }
                    }
                    trace.add("find_lifestyle " + lifestyle);
                    ObjectNode response = parts.addObject().putObject("functionResponse");
                    if (fc.has("id")) response.set("id", fc.get("id"));
                    response.put("name", name);
                    response.putObject("response").set("result", found);
                    continue;
                }
                JsonNode asked = fc.path("args").path("names");
                // A greeting ("cảm ơn") can come back without the argument at all: nothing to look up.
                if (asked.isMissingNode()) asked = JSON.createArrayNode();
                if (!asked.isArray()) throw new IllegalStateException(name + " names is not a list: " + asked);
                Set<String> names = new LinkedHashSet<>();
                for (JsonNode n : asked) {
                    String s = n.asString("").trim();
                    if (!s.isEmpty() && names.size() < MAX_NAMES) names.add(s);
                }

                JsonNode found;
                if ("find_foods".equals(name)) {
                    found = names.isEmpty() ? JSON.createArrayNode() : findFoods.apply(List.copyOf(names));
                    found.forEach(foods::add);
                    trace.add(foodTraceLine(names, found));
                } else {
                    modelAsked.addAll(names);
                    if (call == 1 && i == 0) names.addAll(currentMeds);
                    found = names.isEmpty() ? JSON.createArrayNode() : findDrugs.apply(List.copyOf(names));
                    found.forEach(lookups::add);
                    trace.add(traceLine("find_drugs", names, found));
                }

                ObjectNode response = parts.addObject().putObject("functionResponse");
                if (fc.has("id")) response.set("id", fc.get("id"));
                response.put("name", name);
                response.putObject("response").set("result", found);
            }
            contents.add(results);
        }
        // Unreachable: the last call only allows answer, and a call without a function throws above.
        throw new IllegalStateException("no answer after " + MAX_CALLS + " calls");
    }

    static List<String> allowed(int call) {
        if (call == 1) return List.of("find_drugs");
        if (call == MAX_CALLS) return List.of("answer");
        return List.of("find_drugs", "find_foods", "find_lifestyle", "answer");
    }

    private static Result answer(JsonNode args, List<JsonNode> lookups, List<String> trace, List<String> addedMeds,
                                 List<JsonNode> foods, List<String> lifestyle) {
        String text = args.path("text").asString("").trim();
        if (text.isEmpty()) throw new IllegalStateException("answer without text");
        String risk = args.path("risk").asString("").trim().toUpperCase(Locale.ROOT);
        // An unknown risk reads as "ask a pharmacist", never as "no risk".
        JsonNode schedule = args.path("schedule");
        return new Result(text, Verifier.RISKS.contains(risk) ? risk : "CAUTION", lookups, trace, addedMeds,
                schedule.isObject() ? schedule : null, foods, lifestyle);
    }

    /** {@code find_foods ["chuối"] → Chuối tiêu} */
    static String foodTraceLine(Collection<String> names, JsonNode found) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : found) {
            out.add("food".equals(item.path("match").asString(""))
                    ? item.path("food").path("name_vi").asString("")
                    : "∅ " + item.path("query").asString(""));
        }
        return "find_foods " + names.stream().map(n -> "\"" + n + "\"").toList()
                + " → " + (out.isEmpty() ? "∅" : String.join("; ", out));
    }

    /** {@code find_drugs ["Augmentin"] → Augmentin 625mg (Acid clavulanic, Amoxicilin)} */
    public static String traceLine(String label, Collection<String> names, JsonNode found) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : found) {
            List<String> monographs = new ArrayList<>();
            for (JsonNode m : item.path("monographs")) monographs.add(m.path("active_ingredient_name").asString(""));
            switch (item.path("match").asString("")) {
                case "ingredient" -> out.add(String.join(", ", monographs));
                case "product" -> out.add(item.path("product").path("ten_thuoc").asString("")
                        + (monographs.isEmpty() ? "" : " (" + String.join(", ", monographs) + ")"));
                default -> out.add("∅ " + item.path("query").asString(""));
            }
        }
        return label + " " + names.stream().map(n -> "\"" + n + "\"").toList()
                + " → " + (out.isEmpty() ? "∅" : String.join("; ", out));
    }
}
