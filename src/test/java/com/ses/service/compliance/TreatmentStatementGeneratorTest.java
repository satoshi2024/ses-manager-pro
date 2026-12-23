package com.ses.service.compliance;

import com.ses.entity.Contract;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1026: 雇入れ時・派遣時の待遇明示書の項目と、マネージャー／営業向けの伏せ方。
 * どちらの方式でも「説明を求めることができる」旨と申出先を必ず印字する。
 */
class TreatmentStatementGeneratorTest {

    private final ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(null);

    private ComplianceDocumentGenerator.TreatmentStatementData data(String scheme, Integer target) {
        return new ComplianceDocumentGenerator.TreatmentStatementData(
                "山田太郎", "SES株式会社", scheme, target, LocalDate.of(2027, 3, 31),
                1, 0, 1, "職務と能力に応じて決定する", "年次有給休暇は法定どおり",
                "人事部が受け付ける", "人事部（電話 03-0000-0000）");
    }

    private Map<String, String> rows(String type, String maskLevel,
                                     ComplianceDocumentGenerator.TreatmentStatementData data) {
        ComplianceDocumentGenerator.Content content = generator.build(
                new Contract(), null, type, maskLevel, "山田太郎", null, false, data);
        return content.sections().stream()
                .flatMap(section -> section.rows().stream())
                .collect(Collectors.toMap(
                        ComplianceDocumentGenerator.Row::labelKey,
                        row -> row.value() == null ? "" : row.value(),
                        (first, second) -> first));
    }

    @Test
    void 協定方式の派遣時明示書に協定対象と説明を求められる旨が出る() {
        Map<String, String> rows = rows(ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT,
                "FULL", data(TreatmentScheme.LABOR_AGREEMENT, 1));
        assertThat(rows).containsEntry("cpp.treatmentScheme", "労使協定方式");
        assertThat(rows.get("doc.treatment.agreementTarget")).contains("協定対象");
        assertThat(rows).containsEntry("doc.treatment.agreementValidTo", "2027年3月31日（水）");
        assertThat(rows.values()).anyMatch(value -> value.contains("説明を求めることができる"));
        assertThat(rows).containsEntry("doc.treatment.explanationContact", "人事部（電話 03-0000-0000）");
        // 協定方式では賃金の決定・休暇・昇給等は派遣時明示の項目ではない。
        assertThat(rows).doesNotContainKeys(
                "doc.treatment.wageDetermination", "doc.treatment.leave",
                "doc.treatment.salaryRaise", "doc.treatment.bonus");
    }

    @Test
    void 均等均衡方式の派遣時明示書に賃金休暇昇給退職手当賞与が出る() {
        Map<String, String> rows = rows(ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT,
                "FULL", data(TreatmentScheme.CLIENT_EQUAL_BALANCED, 0));
        assertThat(rows).containsEntry("cpp.treatmentScheme", "派遣先均等・均衡方式");
        assertThat(rows).containsEntry("doc.treatment.wageDetermination", "職務と能力に応じて決定する");
        assertThat(rows).containsEntry("doc.treatment.leave", "年次有給休暇は法定どおり");
        assertThat(rows.keySet()).contains(
                "doc.treatment.salaryRaise", "doc.treatment.retirementAllowance", "doc.treatment.bonus");
        assertThat(rows.values()).anyMatch(value -> value.contains("説明を求めることができる"));
        assertThat(rows).containsKey("doc.treatment.explanationContact");
    }

    @Test
    void 雇入れ時明示書に昇給退職手当賞与と協定の末日と苦情の処理が出る() {
        Map<String, String> rows = rows(ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                "FULL", data(TreatmentScheme.LABOR_AGREEMENT, 1));
        assertThat(rows.keySet()).contains(
                "doc.treatment.salaryRaise", "doc.treatment.retirementAllowance", "doc.treatment.bonus",
                "doc.treatment.agreementTarget", "doc.treatment.agreementValidTo",
                "doc.treatment.complaintHandling", "doc.treatment.explanationContact");
        assertThat(rows).containsEntry("doc.treatment.agreementValidTo", "2027年3月31日（水）");
        assertThat(rows.values()).anyMatch(value -> value.contains("説明を求めることができる"));
    }

    @Test
    void マネージャーには方式と協定期限だけ営業には協定対象か否かだけが見える() {
        ComplianceDocumentGenerator.TreatmentStatementData data =
                data(TreatmentScheme.CLIENT_EQUAL_BALANCED, 1);
        Map<String, String> manager = rows(
                ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT, "MASK", data);
        assertThat(manager).containsEntry("cpp.treatmentScheme", "派遣先均等・均衡方式");
        assertThat(manager).containsEntry("doc.treatment.agreementValidTo", "2027年3月31日（水）");
        assertThat(manager.values()).doesNotContain(
                "職務と能力に応じて決定する", "年次有給休暇は法定どおり");

        Map<String, String> sales = rows(
                ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT, "LIMITED", data);
        assertThat(sales.get("doc.treatment.agreementTarget")).contains("協定対象");
        assertThat(sales.values()).doesNotContain(
                "派遣先均等・均衡方式", "2027年3月31日（水）",
                "職務と能力に応じて決定する", "年次有給休暇は法定どおり");
    }

    @Test
    void 旧自由入力の待遇方式は原文のまま読める() {
        assertThat(TreatmentScheme.japaneseLabel("協定方式（旧）")).isEqualTo("協定方式（旧）");
        Map<String, String> rows = rows(ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT,
                "FULL", data("協定方式（旧）", 1));
        assertThat(rows).containsEntry("cpp.treatmentScheme", "協定方式（旧）");
    }

    @Test
    void 明示書の種類が文書種別一覧に入っている() {
        assertThat(ComplianceDocumentGenerator.DOCUMENT_TYPES).contains(
                ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT);
        assertThat(List.of("HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT"))
                .allMatch(ComplianceDocumentGenerator::isTreatmentStatement);
    }
}
