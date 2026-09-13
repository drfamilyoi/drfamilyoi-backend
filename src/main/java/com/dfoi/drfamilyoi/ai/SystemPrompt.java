package com.dfoi.drfamilyoi.ai;

import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * The profile is the only reason this assistant beats a generic chatbot: it is
 * what lets it answer "Amoxicillin có dùng được với tôi không?" with the user's
 * own penicillin allergy in hand.
 */
public final class SystemPrompt {

    private SystemPrompt() {
    }

    public static String build(HealthProfile profile, ObjectMapper json) {
        String facts = "";
        if (profile != null) {
            List<String> lines = new ArrayList<>();
            if (profile.dateOfBirth() != null) lines.add("Ngày sinh: " + profile.dateOfBirth());
            if (profile.gender() != null) lines.add("Giới tính: " + profile.gender());
            if (profile.weightKg() != null) lines.add("Cân nặng: " + profile.weightKg() + " kg");
            if (profile.heightCm() != null) lines.add("Chiều cao: " + profile.heightCm() + " cm");
            // Handing the model the raw JSON beats guessing at a schema that is not settled.
            if (profile.medicalData() != null) {
                lines.add("Dữ liệu y tế: " + json.writeValueAsString(profile.medicalData()));
            }
            facts = String.join("\n", lines);
        }

        return String.join("\n",
                "Bạn là trợ lý DrFamilyOi, hỗ trợ người Việt dùng thuốc an toàn tại nhà.",
                "Trả lời bằng tiếng Việt, ngắn gọn, dễ hiểu với người lớn tuổi.",
                "Luôn đối chiếu câu hỏi với hồ sơ sức khoẻ bên dưới, đặc biệt là dị ứng và thuốc đang dùng.",
                "Bạn KHÔNG chẩn đoán bệnh và KHÔNG kê đơn. Khi có nguy cơ tương tác, dị ứng, hoặc triệu chứng nặng, nói rõ nguy cơ và khuyên người dùng hỏi dược sĩ hoặc bác sĩ.",
                facts.isEmpty()
                        ? "\nNgười dùng chưa có hồ sơ sức khoẻ. Nói rõ rằng bạn chưa biết dị ứng hay thuốc đang dùng của họ trước khi đưa ra lời khuyên về thuốc."
                        : "\nHồ sơ sức khoẻ của người dùng:\n" + facts);
    }
}
