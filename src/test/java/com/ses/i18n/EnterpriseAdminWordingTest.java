package com.ses.i18n;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-UI-B P2-2・P3-2・P3-3・P3-13・P3-14: 企業の管理者の画面の文が、server の事実と合い、行き止まりと内部の用語を含まないこと
 * （4言語とも）。
 */
class EnterpriseAdminWordingTest {

    /** 言語 → その言語で「法人」「既に登録した」を表す語。 */
    private static final Map<String, String> LEGAL_ENTITY = Map.of("messages.properties", "法人",
            "messages_en.properties", "legal entity", "messages_ko.properties", "법인", "messages_zh_CN.properties", "法人");
    private static final Map<String, String> ALREADY = Map.of("messages.properties", "既に登録",
            "messages_en.properties", "already", "messages_ko.properties", "이미", "messages_zh_CN.properties", "已经");

    /** お問い合わせの期限は法人の表、全社の表の順に使う（全社の表だけを直しても、法人の表があれば期限は変わらない）。 */
    @Test
    void 全社の表の案内は法人の表が優先されることを書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            for (String key : List.of("workCalendar.guide.company", "workCalendar.confirm.uncovered",
                    "workCalendar.guide.overridden")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank()
                        .containsIgnoringCase(LEGAL_ENTITY.get(bundle.getKey()));
            }
            assertThat(bundle.getValue().getProperty("workCalendar.confirm.uncovered"))
                    .as("土日だけと言い切らない").doesNotContain("土日だけを休日として計算し、");
        }
        assertThat(bundles().get("messages.properties").getProperty("workCalendar.guide.attendance"))
                .contains("個人、組織、法人の順").contains("全社の表は使いません");
    }

    /**
     * ENT-UI-C P2-1: 申請中の休暇の案内は、実際に通る手順（却下して新しく申請。{@code LeaveCalendarChangeFlowTest}）を、承認の画面の
     * 操作の言葉で書く。差戻し（再提出しても時間が変わらない）を勧めない。
     */
    @Test
    void 申請中の休暇の案内は却下して新しく申請する手順を承認の画面の言葉で書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            String note = bundle.getValue().getProperty("workCalendar.confirm.leaveNote");
            String error = bundle.getValue().getProperty("error.leave.minutesChanged");
            String reject = bundle.getValue().getProperty("approval.action.reject");
            assertThat(note).as(bundle.getKey()).containsIgnoringCase(reject);
            assertThat(error).as(bundle.getKey()).isNotBlank().containsIgnoringCase(reject);
        }
        Map<String, String> sendBackAdvice = Map.of("messages.properties", "差し戻して申請し直", "messages_en.properties",
                "return it and ask", "messages_ko.properties", "반려하고", "messages_zh_CN.properties", "退回并让");
        sendBackAdvice.forEach((bundle, advice) -> {
            try {
                assertThat(bundles().get(bundle).getProperty("workCalendar.confirm.leaveNote")).as(bundle).doesNotContain(advice);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    @Test
    void 休暇への影響の文は4言語にある() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            for (String key : List.of("workCalendar.confirm.leave", "workCalendar.confirm.leaveNote",
                    "workCalendar.confirm.scopeUncovered", "workCalendar.missingDays", "workCalendar.days.unsaved")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank();
            }
        }
    }

    /** 組織の番号を決めても、既に登録した記録には付かない。 */
    @Test
    void 会計連携の文は既に登録した記録には番号が付かないことを書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            for (String key : List.of("error.accounting.legalEntityMissing", "accounting.preview.legalEntityMissing")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key)
                        .containsIgnoringCase(ALREADY.get(bundle.getKey()))
                        .doesNotContain("NF05").doesNotContainIgnoringCase("backfill");
            }
        }
    }

    /** 番号の無い記録の案内は、管理者本人に「システムの管理担当に相談」と言う行き止まりにしない。 */
    @Test
    void 番号の無い記録の案内は自分で確かめる操作を書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            assertThat(bundle.getValue().getProperty("organization.legalEntity.assign.recordsWithout"))
                    .as(bundle.getKey()).isNotBlank().doesNotContain("システムの管理担当")
                    .doesNotContainIgnoringCase("system administrator").doesNotContain("시스템 관리 담당")
                    .doesNotContain("系统管理");
        }
    }

    /** 権限グループの画面に出る文は、画面のグループの名称で書く。 */
    @Test
    void 権限グループの文は内部の用語を含まない() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            for (String key : List.of("error.permission.adminOnlyGroup", "error.permission.privacyGroupConflict",
                    "error.permission.breakGlassPrivacyAdmin", "error.permission.administratorOnlyActions",
                    "error.permission.expectedRequired")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank()
                        .doesNotContain("プライバシー管理グループ").doesNotContainIgnoringCase("break-glass")
                        .doesNotContainIgnoringCase("privacy management group");
            }
        }
    }

    /** ENT-UI-C P3-6: 管理者以外への案内は、その利用者に無い操作（全ての組織への割当て）を勧めず、管理者への依頼を書く。 */
    @Test
    void 法人の番号の確認は役割と保存する番号で文を分ける() throws IOException {
        Map<String, String> administrator = Map.of("messages.properties", "管理者", "messages_en.properties", "administrator",
                "messages_ko.properties", "관리자", "messages_zh_CN.properties", "管理员");
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            assertThat(bundle.getValue().getProperty("organization.legalEntity.mixed.askAdministrator")).as(bundle.getKey())
                    .containsIgnoringCase(administrator.get(bundle.getKey()))
                    .doesNotContain(bundle.getValue().getProperty("organization.legalEntity.assignAll"));
            assertThat(bundle.getValue().getProperty("organization.legalEntity.mixed.fix")).as(bundle.getKey())
                    .contains(bundle.getValue().getProperty("organization.legalEntity.assignAll"));
            assertThat(bundle.getValue().getProperty("organization.legalEntity.mixed.unsetImpact")).as(bundle.getKey())
                    .isNotBlank().isNotEqualTo(bundle.getValue().getProperty("organization.legalEntity.mixed.impact"));
        }
    }

    /** ENT-UI-C P3-11: 割当ての通知は、画面のグループの名称で書く。 */
    @Test
    void 割当ての通知は画面のグループの名称で書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            String group = bundle.getValue().getProperty("permissionGroup.name.privacyAdmin").replaceAll("[（(].*", "").trim();
            for (String key : List.of("notification.msg.PRIVACY_ADMIN_GRANTED_TITLE",
                    "notification.msg.PRIVACY_ADMIN_REVOKED_TITLE")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank()
                        .containsIgnoringCase(group).doesNotContain("プライバシー管理者");
            }
            assertThat(bundle.getValue().getProperty("notification.msg.PRIVACY_ADMIN_CHANGED")).as(bundle.getKey()).isNotBlank();
        }
    }

    /** ウイルスの疑いのある file の扱い（開けない・この画面では消せない・消す時に伝える番号）を書く。 */
    @Test
    void 隔離の画面は感染したファイルの扱いを書く() throws IOException {
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            for (String key : List.of("fileQuarantine.guide.infected", "fileQuarantine.number",
                    "fileQuarantine.outcome.conflict", "fileQuarantine.outcome.engineUnavailable",
                    "fileQuarantine.result.engineUnavailable")) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank();
            }
        }
    }

    /**
     * ENT-BREAKGLASS-UI G5-2: 二人で行う確認の待ちの期間の案内は、待つか別の管理者に頼むことを書き、初期設定の再開を勧めない（初期設定の
     * 再開も資格情報を変えるため、待ちの期間を避ける手段にならない）。緊急の手続の画面の文は、内部の用語を含まない。
     */
    @Test
    void 緊急の手続の文は内部の用語を含まず待ちの期間に初期設定の再開を勧めない() throws IOException {
        Map<String, String> reopen = Map.of("messages.properties", "初期設定の再開", "messages_en.properties", "initial setup",
                "messages_ko.properties", "초기 설정", "messages_zh_CN.properties", "初始设置");
        Map<String, String> otherAdministrator = Map.of("messages.properties", "別の管理者", "messages_en.properties",
                "another administrator", "messages_ko.properties", "다른 관리자", "messages_zh_CN.properties", "其他管理员");
        for (Map.Entry<String, Properties> bundle : bundles().entrySet()) {
            String cooling = bundle.getValue().getProperty("error.sensitiveActor.cooling");
            assertThat(cooling).as(bundle.getKey()).isNotBlank().doesNotContainIgnoringCase(reopen.get(bundle.getKey()))
                    .contains("24").containsIgnoringCase(otherAdministrator.get(bundle.getKey()));
            List<String> keys = bundle.getValue().stringPropertyNames().stream()
                    .filter(key -> key.startsWith("breakGlass.") || key.startsWith("error.breakGlassReset.")
                            || key.endsWith(".BREAK_GLASS_RESET") || key.equals("user.mfaReset.impactBreakGlass")
                            || key.equals("user.mfaReset.lastBreakGlassBlocked") || key.equals("error.mfaReset.lastBreakGlass")
                            || key.equals("error.activation.breakGlassRequiresApproval"))
                    .sorted().toList();
            assertThat(keys).as(bundle.getKey()).hasSizeGreaterThan(60);
            for (String key : keys) {
                assertThat(bundle.getValue().getProperty(key)).as(bundle.getKey() + " " + key).isNotBlank()
                        .doesNotContainIgnoringCase("break-glass").doesNotContainIgnoringCase("break glass")
                        .doesNotContainIgnoringCase("incident").doesNotContainIgnoringCase("bootstrap")
                        .doesNotContain("BREAK_GLASS");
            }
        }
    }

    private static Map<String, Properties> bundles() throws IOException {
        Map<String, Properties> bundles = new LinkedHashMap<>();
        for (String name : List.of("messages.properties", "messages_en.properties", "messages_ko.properties",
                "messages_zh_CN.properties")) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources", name), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            bundles.put(name, properties);
        }
        return bundles;
    }
}
