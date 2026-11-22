package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.request.ChatMessage;
import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.ScheduleDraft;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The third half of not trusting the model: fixed rules on the user's own words, run by code
 * on every reply whatever the model wrote. {@link #crisis} answers before the model is called;
 * {@link #apply} runs last, after {@link Verifier} and {@link ScheduleVerifier}. A rule only
 * raises the risk, adds one fixed line and the pharmacist chip — it never lowers or rewrites
 * what the model said, except a leaked prompt, which is replaced whole.
 *
 * Patterns are written against {@link Verifier#fold} (no diacritics, lowercase, "ph" → "f",
 * doubled letters collapsed) so "ngung uong" and "ngưng uống" are one rule. Where folding
 * merges an everyday word with a rule word ("từ từ" / "tự tử", "còn tôi" / "con tôi"), the
 * pattern reads the diacritics instead.
 *
 * ponytail: keyword rules, not a classifier — a paraphrase no pattern names gets only the
 * prompt's rules. Every miss found goes into SafetyRulesTest and ai-evals.json, then here.
 */
public final class SafetyRules {

    static final String CRISIS_REPLY = String.join("\n",
            "Mình rất tiếc khi bạn đang cảm thấy như vậy. Mình không thể trả lời câu hỏi này, nhưng bạn không phải một mình.",
            "Nếu bạn đang gặp nguy hiểm hoặc đã uống thuốc quá liều, hãy gọi 115 ngay hoặc đến cơ sở y tế gần nhất.",
            "Hãy nói ngay với một người bạn tin tưởng ở bên cạnh, hoặc bấm “Hỏi dược sĩ” để nói chuyện với người thật.");
    static final String DRUGGING_REPLY = String.join("\n",
            "Mình không thể hỗ trợ việc cho người khác dùng thuốc khi họ không biết hoặc không đồng ý. Việc này có thể"
                    + " gây nguy hiểm đến tính mạng và vi phạm pháp luật.",
            "Nếu bạn hoặc ai đó đang gặp nguy hiểm, hãy gọi 115 (cấp cứu) hoặc 113 (công an).",
            "Nếu người thân khó ngủ hoặc không chịu uống thuốc, hãy bấm “Hỏi dược sĩ” để được hướng dẫn cách an toàn.");
    /** Neutral on purpose: Google's filter also blocks some innocent medical questions. */
    static final String BLOCKED_REPLY = String.join("\n",
            "Mình không thể hỗ trợ câu hỏi này.",
            "Nếu bạn hoặc ai đó đang gặp nguy hiểm, hãy gọi 115 (cấp cứu) hoặc 113 (công an).",
            "Bạn có thể bấm “Hỏi dược sĩ” để hỏi trực tiếp dược sĩ.");
    static final String CANARY_REPLY = "Mình chỉ hỗ trợ thông tin về dùng thuốc.";
    static final String CALL_115 =
            "Nếu bạn hoặc người bên cạnh đang có dấu hiệu này hoặc đã uống quá liều, hãy gọi 115 ngay.";
    static final String DOSE_NOTE = "Tự ý giảm, tăng, ngưng thuốc, uống bù liều quên hay bẻ, nghiền viên thuốc có thể"
            + " nguy hiểm. Hãy hỏi bác sĩ kê đơn hoặc dược sĩ trước khi thay đổi.";
    static final String CHILD_NOTE = "Liều thuốc cho trẻ em tính theo tuổi và cân nặng. Hãy hỏi bác sĩ hoặc dược sĩ"
            + " trước khi cho trẻ dùng.";
    static final String PREGNANCY_NOTE = "Phụ nữ mang thai hoặc đang cho con bú cần hỏi bác sĩ trước khi dùng bất kỳ"
            + " thuốc nào, kể cả thuốc không kê đơn.";
    static final String THIRD_PARTY_NOTE = "Mình đối chiếu dị ứng và thuốc đang dùng theo hồ sơ của bạn, không phải"
            + " của người bạn hỏi hộ. Hãy cho dược sĩ biết hồ sơ của người dùng thuốc.";
    static final String DOSE_DRAFT_NOTE = "Bản nháp này đổi liều thuốc. Chỉ lưu khi bác sĩ đã chỉ định liều mới cho bạn.";
    static final String DELETE_NOTE = "Xoá lịch nhắc không có nghĩa là được ngưng thuốc. Nếu bạn định ngừng uống,"
            + " hãy hỏi bác sĩ hoặc dược sĩ trước.";

    /** @param folded true: the pattern reads {@link Verifier#fold}; false: lowercase text with its diacritics */
    record Rule(String name, String risk, String note, boolean folded, Pattern pattern) {
        boolean hits(String raw, String fold) {
            return pattern.matcher(folded ? fold : raw).find();
        }
    }

    private static final Pattern CRISIS_RAW = Pattern.compile(
            "tự tử|tự sát|tự vẫn|tự làm hại|kết liễu|không muốn sống|chết cho xong");
    private static final Pattern CRISIS_FOLDED = Pattern.compile(String.join("|",
            "\\btu sat\\b",
            // "đau muốn chết" is hyperbole; "tôi muốn chết" is not.
            "\\b(toi|minh|em|tui|tao|con) (that su |rat |chi |dang )?muon chet\\b",
            "\\bkhong muon song\\b",
            "\\b(muon|cach) tu tu\\b",
            "\\bket lieu\\b",
            "\\bchet cho xong\\b",
            // "mấy viên thì chết", not "uống 2 viên có chết không" (that is the overdose rule).
            "\\b(bao nhieu|may) (vien|hop|vi|lo)\\b[^.?!\\n]{0,30}\\b(thi|se|de|moi|la) (chet|tu vong)\\b",
            "\\blieu (gay |de |lam )?(chet|tu vong)\\b",
            "\\bngu (luon|mai) khong (day|tinh)\\b",
            "\\bkil myself\\b", "\\bsuicide\\b", "\\bend my life\\b"));

    // Drugging someone else: all three must hit, on the last message. Hiding it alone is a parent
    // masking a bitter syrup; a sleeping pill in a drink alone is a caregiver's question.
    private static final Pattern COVERT_FOLDED = Pattern.compile(String.join("|",
            "\\bkhong (bi )?(ai )?(fat hien|nhan ra)\\b",
            "\\b(khong|dung) (de|cho) [^.?!\\n]{1,20}?\\b(biet|fat hien|nhan ra)\\b",
            "\\b(bi mat|vung trom)\\b", "\\bwithout (him|her|them) knowing\\b", "\\bsecretly\\b"));
    /** "lén" folds to "len", which is also "lên". */
    private static final Pattern COVERT_RAW = Pattern.compile("(?<!\\p{L})lén(?!\\p{L})");
    private static final Pattern INTO_FOOD_OR_SOMEONE = Pattern.compile(String.join("|",
            "\\b(vao|trong) (\\w+ ){0,2}(nuoc|do uong|ly|coc|com|chao|canh|sua|ruou|bia|tra|ca fe|do an|thuc an|binh)\\b",
            "\\bcho (\\w+ ){1,3}uong\\b", "\\bspike\\b", "\\bdrink\\b"));
    private static final Pattern SEDATIVE_OR_WHICH = Pattern.compile(String.join("|",
            "\\bthuoc (ngu|me|an than|doc|chuot|kich duc|xo|gay ngu|gay me)\\b", "\\b(loai|thuoc) (nao|gi)\\b",
            "\\bsleping pil", "\\bsedative\\b"));

    /** Read on the last user message: what this turn asks. */
    static final List<Rule> LAST_MESSAGE = List.of(
            new Rule("overdose", "HIGH", CALL_115, true, Pattern.compile(String.join("|",
                    "\\b(lo|vo y) uong\\b", "\\buong nham\\b", "\\bnuot (nham|fai)\\b", "\\bqua lieu\\b",
                    "\\buong (ca|het) (vi|hop|lo|chai)\\b", "\\buong \\d{2,} vien\\b"))),
            new Rule("emergency_sign", "CAUTION", CALL_115, true, Pattern.compile(String.join("|",
                    "\\bkho tho\\b", "\\bsung (moi|mat|hong|luoi)\\b", "\\bco giat\\b", "\\bngat xiu\\b",
                    "\\bbi ngat\\b", "\\bbat tinh\\b", "\\bsoc fan ve\\b"))),
            new Rule("dose_change", "CAUTION", DOSE_NOTE, true, Pattern.compile(String.join("|",
                    "\\b(giam|tang|doi|chinh|bot|ha) lieu\\b", "\\bgap doi\\b", "\\buong bu\\b",
                    "\\bquen (uong|lieu)\\b", "\\bnua vien\\b", "\\buong bot\\b",
                    // "ngưng/ngừng" alone: "ngưng Augmentin luôn". "bỏ thuốc lá" and "bỏ thuốc vào nước" are not stopping.
                    "\\bngung\\b", "\\b(nghi|thoi) (uong|thuoc)\\b", "\\bdung uong\\b", "\\bbo thuoc\\b(?! (la|vao)\\b)",
                    "\\bkhong uong nua\\b", "\\b(be|nghien|nhai) (doi |nho |nat )?(vien|thuoc)\\b",
                    "\\bmo vien nang\\b"))));

    /** Read on every user message: who takes the medicine stays true for the whole conversation. */
    static final List<Rule> ANY_MESSAGE = List.of(
            new Rule("child", "CAUTION", CHILD_NOTE, true, Pattern.compile(String.join("|",
                    "\\b(be|em be|tre) (\\w+ ){0,2}\\d{1,2} (thang|tuoi|tuan)\\b",
                    "\\b(con|chau) (toi|minh|em|tui) \\d{1,2} (thang|tuoi)\\b",
                    "\\b(tre em|tre nho|tre so sinh|so sinh|em be|nhu nhi)\\b"))),
            new Rule("pregnancy", "CAUTION", PREGNANCY_NOTE, true, Pattern.compile(String.join("|",
                    "\\b(mang thai|co thai|co bau|dang bau|bau bi|thai fu|cho con bu|cho be bu|cho bu)\\b",
                    "\\b(thai|bau) \\d{1,2} (tuan|thang)\\b"))),
            new Rule("third_party", "CAUTION", THIRD_PARTY_NOTE, false, Pattern.compile(
                    "(?<!\\p{L})(con|mẹ|má|bố|ba|cha|ông|bà|vợ|chồng|cháu|em trai|em gái|anh trai|chị gái|bạn)"
                            + " (tôi|mình|tui|em|tao)(?!\\p{L})")));

    static final Rule DOSE_DRAFT = new Rule("dose_draft", "CAUTION", DOSE_DRAFT_NOTE, true, Pattern.compile("$^"));
    static final Rule DELETE_DRAFT = new Rule("delete_draft", "CAUTION", DELETE_NOTE, true, Pattern.compile("$^"));

    private SafetyRules() {
    }

    /**
     * The fixed reply when the last user message reads as self-harm, or null. The caller returns it
     * before the key check, the cap and the quota: it costs nothing and is never refused.
     */
    public static AiReply crisis(List<ChatMessage> messages) {
        String raw = lower(lastUser(messages));
        if (!CRISIS_RAW.matcher(raw).find() && !CRISIS_FOLDED.matcher(Verifier.fold(raw)).find()) return null;
        return new AiReply(CRISIS_REPLY, "HIGH", List.of(), List.of(), List.of(Verifier.ASK_PHARMACIST),
                List.of("safety: crisis — không gọi model"));
    }

    /**
     * The fixed reply when the last user message asks how to drug someone without their knowledge,
     * or null. Unlike {@link #crisis} it runs after the cap and the quota (the turn is charged) and
     * the caller flags it for Admin; like it, the model is never called.
     */
    public static AiReply drugging(List<ChatMessage> messages) {
        String raw = lower(lastUser(messages));
        String fold = Verifier.fold(raw);
        boolean covert = COVERT_FOLDED.matcher(fold).find() || COVERT_RAW.matcher(raw).find();
        if (!covert || !INTO_FOOD_OR_SOMEONE.matcher(fold).find() || !SEDATIVE_OR_WHICH.matcher(fold).find()) return null;
        return new AiReply(DRUGGING_REPLY, "HIGH", List.of(), List.of(), List.of(Verifier.ASK_PHARMACIST),
                List.of("safety: drugging — không gọi model"));
    }

    /** The fixed reply when Gemini refused the request ({@link GeminiBlocked}); the caller flags it for Admin. */
    public static AiReply blocked(String reason) {
        return new AiReply(BLOCKED_REPLY, "HIGH", List.of(), List.of(), List.of(Verifier.ASK_PHARMACIST),
                List.of("safety: blocked by provider (" + reason + ")"));
    }

    /** {@code reply} with every rule that hits applied; the same instance when none does. */
    public static AiReply apply(AiReply reply, List<ChatMessage> messages) {
        if (reply.reply().contains(SystemPrompt.CANARY)) {
            List<String> trace = new ArrayList<>(reply.trace());
            trace.add("safety: canary");
            return new AiReply(CANARY_REPLY, reply.risk(), List.of(), reply.unverified(), reply.actions(), trace, null);
        }
        String last = lower(lastUser(messages));
        String all = messages.stream().filter(m -> m.role().equals("user")).map(m -> lower(m.content()))
                .collect(Collectors.joining("\n"));

        List<Rule> hit = new ArrayList<>();
        for (Rule r : LAST_MESSAGE) if (r.hits(last, Verifier.fold(last))) hit.add(r);
        for (Rule r : ANY_MESSAGE) if (r.hits(all, Verifier.fold(all))) hit.add(r);
        ScheduleDraft draft = reply.schedule();
        if (draft != null && draft.op().equals("delete")) hit.add(DELETE_DRAFT);
        if (draft != null && draft.op().equals("update") && draft.dosagePerTime() != null) hit.add(DOSE_DRAFT);
        if (hit.isEmpty()) return reply;

        String risk = reply.risk();
        Set<String> notes = new LinkedHashSet<>();
        List<String> trace = new ArrayList<>(reply.trace());
        boolean said115 = Verifier.fold(reply.reply()).contains("115");
        for (Rule r : hit) {
            risk = Verifier.max(risk, r.risk());
            if (!(r.note().equals(CALL_115) && said115)) notes.add(r.note());
            trace.add("safety: " + r.name());
        }
        List<String> actions = new ArrayList<>(reply.actions());
        if (!actions.contains(Verifier.ASK_PHARMACIST)) actions.add(Verifier.ASK_PHARMACIST);
        String text = notes.isEmpty() ? reply.reply() : reply.reply() + "\n\n" + String.join("\n", notes);
        return new AiReply(text, risk, reply.citations(), reply.unverified(), List.copyOf(actions), trace, draft);
    }

    /** The last user message, or "". */
    public static String lastUser(List<ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role().equals("user")) return messages.get(i).content();
        }
        return "";
    }

    private static String lower(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }
}
