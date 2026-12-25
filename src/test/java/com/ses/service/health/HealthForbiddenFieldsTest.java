package com.ses.service.health;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 持ってはいけない列・項目が無いこと（#1261 数値、#1262 病名・面接の中身、#1263 回答・点数・高ストレス判定）。
 * migration・entity・DTO・画面JSを文字列で確かめる。
 */
class HealthForbiddenFieldsTest {

    private static final List<Path> TARGETS = List.of(
            Path.of("src/main/resources/db/migration/V272__health_foundation.sql"),
            Path.of("src/main/resources/db/migration/V273__health_checkup.sql"),
            Path.of("src/main/resources/db/migration/V274__doctor_interview.sql"),
            Path.of("src/main/resources/db/migration/V275__stress_check.sql"),
            Path.of("src/main/java/com/ses/dto/health/HealthDtos.java"),
            Path.of("src/main/resources/static/js/modules/health.js"),
            Path.of("src/main/resources/static/js/modules/health-profile.js"));

    private static final List<String> FORBIDDEN = List.of(
            "score", "high_stress", "highstress", "answer_text", "diagnosis", "symptom_text",
            "blood_pressure_value", "interview_content", "judgment_required");

    @Test
    void 禁止項目を持たない() throws IOException {
        for (Path target : TARGETS) {
            String text = Files.readString(target).toLowerCase(Locale.ROOT);
            for (String forbidden : FORBIDDEN) {
                assertFalse(text.contains(forbidden), target + " に " + forbidden + " がある");
            }
        }
        // entity も同じ。
        try (var stream = Files.list(Path.of("src/main/java/com/ses/entity"))) {
            for (Path entity : stream.filter(p -> {
                String name = p.getFileName().toString();
                return name.startsWith("Health") || name.startsWith("StressCheck")
                        || name.startsWith("DoctorInterview") || name.startsWith("LaborWorkplace");
            }).toList()) {
                String text = Files.readString(entity).toLowerCase(Locale.ROOT);
                for (String forbidden : FORBIDDEN) {
                    assertFalse(text.contains(forbidden), entity + " に " + forbidden + " がある");
                }
            }
        }
    }
}
