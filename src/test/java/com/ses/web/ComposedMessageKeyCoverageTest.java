package com.ses.web;

import com.ses.privacy.production.retention.hold.PrivacyHoldDecisions;
import com.ses.privacy.production.retention.hold.PrivacyHoldGate;
import com.ses.privacy.production.retention.hold.PrivacyHoldJournal;
import com.ses.privacy.production.retention.hold.PrivacyHoldTargetType;
import com.ses.service.lifecycle.LifecycleType;
import com.ses.service.lifecycle.impl.LifecycleTemplateServiceImpl;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RB-PRERUN 追加 P3-4: 画面部品（{@code static/js/modules/*.js}）が値を連結して文言keyを作る箇所
 * （{@code this.t('prefix.' + 値)}・{@code SES.i18n.t('prefix.' + 値)}・{@code t('prefix.' + 値)}・template literal）を
 * すべて列挙し、台帳（{@link #registry()}）に載っていることを確かめる。
 *
 * <ul>
 *   <li>値域を持つ箇所: 値はAPIが返しうる値の正本（DBのCHECK制約・Javaのenum／定数・JSの定数）から読み、
 *       接頭辞 × 値のkeyが4言語の全bundleにあること（欠けると画面にkey名がそのまま出る。RB-PRERUN 6 の
 *       {@code lifecycle.dual.decision.REJECTED} と同じ型の不具合）。</li>
 *   <li>値域を読めない箇所: 第2引数で値そのものへfallbackしていること（keyが欠けてもkey名は出ず値が出る）を確かめ、
 *       理由を台帳に書く。fallbackの無い連結を値域なしで台帳に載せることはできない。</li>
 *   <li>台帳に無い連結を足す、または台帳の箇所が無くなると失敗する（列挙の漏れと古い台帳の両方を防ぐ）。</li>
 * </ul>
 *
 * <p>RB-POSTLAUNCH E-3・P3-B で次を足した。</p>
 * <ul>
 *   <li>fallback は「第2引数がある」だけでなく、連結した値そのもの（{@code String(値)}・括弧は同じとみなす）であること。
 *       値以外へ fallback する箇所は、その式を台帳（{@link Entry#fallbackTo}）に書いたものだけを認める。
 *       第2引数が配列（文言の引数）なら fallback ではない。</li>
 *   <li>変数に入れた接頭辞（{@code const P = 'x.'; t(P + 値)}）と、別名関数を経由した連結（{@code t} を呼ぶ小さな関数:
 *       {@code h('x.' + 値)} のように key を渡すものと、{@code label('x.', 値)} のように接頭辞と値を渡して中で連結するもの）
 *       も検出する。別名の fallback は関数の中の第2引数を呼出しの実引数で置き換えて比べる。</li>
 *   <li>接頭辞を解決できない連結（関数の外から来た変数や式 + 値）は台帳で値域を持てないため、検出して失敗させる。</li>
 * </ul>
 *
 * <p>限界: 別名は同じfile内の小さな関数（本体が約400文字以内）だけを見る。他のfileで定義した関数、{@code call}・
 * {@code apply}・object の property 経由の呼出し、2段以上の関数を通して渡した接頭辞は検出しない。{@code common.js} の
 * {@code SES.i18n.e}（{@code 'enum.' + group + '.' + code}）は {@code EnumMessageTranslationTest} の範囲。</p>
 */
class ComposedMessageKeyCoverageTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path MODULES = RESOURCES.resolve("static/js/modules");
    private static final Path MAIN_JAVA = Path.of("src/main/java");
    private static final List<String> BUNDLES = List.of("messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");
    /** 文言の呼出し: t / this.t / SES.i18n.t。 */
    private static final Pattern T_CALL = Pattern.compile("(?:SES\\.i18n\\.t|this\\.t|(?<![\\w.$])t)\\(");
    /** 接頭辞の定数: {@code const P = 'x.y.';}。 */
    private static final Pattern PREFIX_CONSTANT = Pattern.compile(
            "(?:const|let|var)\\s+([A-Za-z_$][\\w$]*)\\s*=\\s*(['\"])([A-Za-z][A-Za-z0-9_.]*\\.)\\2\\s*[;,\\n]");
    private static final Pattern LITERAL_PREFIX = Pattern.compile(
            "(['\"])([A-Za-z][A-Za-z0-9_.]*\\.)\\1\\s*\\+\\s*(.+)", Pattern.DOTALL);
    private static final Pattern IDENTIFIER_PREFIX = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*\\+\\s*(.+)", Pattern.DOTALL);
    private static final Pattern PREFIX_LITERAL = Pattern.compile("(['\"])([A-Za-z][A-Za-z0-9_.]*\\.)\\1");
    private static final Pattern TEMPLATE_KEY = Pattern.compile("`([^`$]*)\\$\\{.*", Pattern.DOTALL);
    private static final Pattern IDENTIFIER = Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*");
    /** 別名関数の定義（function 宣言・function 式・arrow）。group(1)=名前、group(2)=引数。 */
    private static final List<Pattern> ALIAS_DEFINITIONS = List.of(
            Pattern.compile("function\\s+([A-Za-z_$][\\w$]*)\\s*\\(([^)]*)\\)\\s*\\{"),
            Pattern.compile("([A-Za-z_$][\\w$]*)\\s*[:=]\\s*function\\s*\\(([^)]*)\\)\\s*\\{"),
            Pattern.compile("([A-Za-z_$][\\w$]*)\\s*=\\s*\\(([^)]*)\\)\\s*=>"),
            Pattern.compile("([A-Za-z_$][\\w$]*)\\s*=\\s*([A-Za-z_$][\\w$]*)\\s*=>"));
    /** 別名とみなす関数の本体の上限（文字数）。 */
    private static final int ALIAS_BODY_LIMIT = 400;
    private static final Pattern MIGRATION_FILE = Pattern.compile("^V([0-9]+(?:[._][0-9]+)*)__.+\\.sql$");

    /**
     * 連結箇所（file・接頭辞・連結した値の式・第2引数の式・template literal か・経由した別名・行）。
     * {@code fallback} は第2引数の式（無ければ null）。
     */
    private record Site(String file, String prefix, String operand, String fallback, boolean template, String via,
                        int line) {
        String key() {
            return file + "|" + prefix;
        }

        String where() {
            return file + ":" + line + (via == null ? "" : " (" + via + "() 経由)");
        }
    }

    /** 台帳の1件: 値域（values が null ならfallback扱いで reason が必須）。値以外の fallback は式を書く。 */
    private record Entry(Set<String> values, String reason, String expectedFallback) {
        static Entry domain(Set<String> values, String source) {
            return new Entry(values, source, null);
        }

        /** 値そのものへ fallback する箇所。 */
        static Entry fallback(String reason) {
            return new Entry(null, reason, null);
        }

        /** 値以外（値から作る表示・入力欄の文言等）へ fallback する箇所。その式を書く。 */
        static Entry fallbackTo(String reason, String expression) {
            return new Entry(null, reason, expression);
        }

        /**
         * 値域を持ち、第2引数が値そのものでない箇所（値以外への fallback か、文言の位置引数の件数等）。値域の key は4言語に要り、
         * 第2引数はその式に限る。
         */
        static Entry domainWith(Set<String> values, String source, String secondArgument) {
            return new Entry(values, source, secondArgument);
        }
    }

    /** 1 file の走査結果。 */
    private record Scan(List<Site> sites, List<String> unresolved) {
    }

    @Test
    void 画面部品の連結keyはすべて台帳にあり値域のkeyは4言語にあり値域の無いものは値へfallbackする() throws Exception {
        Scan scan = scan();
        List<Site> sites = scan.sites();
        Map<String, Entry> registry = registry();

        assertThat(scan.unresolved())
                .as("接頭辞を解決できない連結（関数の外から来た変数・式 + 値）。台帳で値域を持てないため、接頭辞を文字列literalか"
                        + "同じfileの定数にする")
                .isEmpty();
        Set<String> scanned = new TreeSet<>();
        sites.forEach(site -> scanned.add(site.key()));
        assertThat(sites).as("連結箇所を読めていること").hasSizeGreaterThanOrEqualTo(50);
        assertThat(sites.stream().filter(site -> site.via() != null).count())
                .as("別名関数を経由した連結を読めていること").isGreaterThanOrEqualTo(10);
        assertThat(new TreeSet<>(registry.keySet()))
                .as("連結箇所の台帳（新しい連結は値域かfallbackの理由を付けて台帳へ足す。消した連結は台帳から外す）")
                .isEqualTo(scanned);

        List<String> problems = new ArrayList<>();
        Map<String, Properties> bundles = new LinkedHashMap<>();
        for (String bundle : BUNDLES) {
            bundles.put(bundle, load(bundle));
        }
        for (Site site : sites) {
            Entry entry = registry.get(site.key());
            assertThat(entry.reason()).as(site.key() + " の根拠").isNotBlank();
            if (site.operand() != null && hasTopLevelPlus(site.operand())) {
                problems.add(site.where() + " " + site.prefix() + " は値の後にも連結している（接頭辞 × 値の台帳で表せない）");
            }
            if (site.fallback() != null && !acceptableFallback(site, entry)) {
                problems.add(site.where() + " " + site.prefix() + " のfallback「" + site.fallback()
                        + "」が値そのもの（" + site.operand() + "）でも台帳の式でもない");
            }
            if (entry.values() == null) {
                if (site.fallback() == null) {
                    problems.add(site.where() + " " + site.prefix()
                            + " は値域が無いのに第2引数のfallbackも無い（keyが欠けるとkey名が画面に出る）");
                }
                continue;
            }
            assertThat(entry.values()).as(site.key() + " の値域").isNotEmpty();
            for (String value : entry.values()) {
                String key = site.prefix() + value;
                bundles.forEach((bundle, properties) -> {
                    String message = properties.getProperty(key);
                    if (message == null || message.isBlank()) {
                        problems.add(bundle + ": " + key + "（" + site.where() + "）");
                    }
                });
            }
        }
        // 台帳に書いた値以外のfallbackの式が今も使われていること（古い台帳を残さない）
        registry.forEach((key, entry) -> {
            if (entry.expectedFallback() != null && sites.stream().noneMatch(site -> site.key().equals(key)
                    && site.fallback() != null
                    && normalize(site.fallback()).equals(normalize(entry.expectedFallback())))) {
                problems.add(key + " の台帳のfallbackの式「" + entry.expectedFallback() + "」が使われていない");
            }
        });
        assertThat(problems).as("連結keyの欠落・fallback無し・値以外へのfallback").isEmpty();
    }

    /** 走査そのものの確認（別名関数・変数の接頭辞・fallbackの比較・解決できない連結）。 */
    @Test
    void 走査は別名関数と変数の接頭辞の連結も検出し値以外のfallbackと解決できない連結を見分ける() {
        String code = String.join("\n",
                "const PREFIX = 'a.b.';",
                "function lbl(prefix, value) { return t(prefix + value, String(value)); }",
                "const h = (k, fb) => SES.i18n.t(k, fb);",
                "x = t(PREFIX + v, v);",
                "y = lbl('c.d.', row.kind);",
                "z = h('e.f.' + u, u);",
                "w = this.t('g.h.' + s, [s]);",
                "q = t(dynamic + '.x');",
                "p = SES.i18n.t(`i.j.${k}`);",
                "");
        Scan scan = scanFile("sample.js", code);
        Map<String, Site> byPrefix = new TreeMap<>();
        scan.sites().forEach(site -> byPrefix.put(site.prefix(), site));
        assertThat(byPrefix.keySet()).containsExactly("a.b.", "c.d.", "e.f.", "g.h.", "i.j.");
        assertThat(byPrefix.get("c.d.").via()).isEqualTo("lbl");
        assertThat(byPrefix.get("c.d.").operand()).isEqualTo("row.kind");
        assertThat(byPrefix.get("e.f.").via()).isEqualTo("h");
        assertThat(byPrefix.get("i.j.").template()).isTrue();
        Entry valueFallback = Entry.fallback("値");
        assertThat(acceptableFallback(byPrefix.get("a.b."), valueFallback)).isTrue();
        assertThat(acceptableFallback(byPrefix.get("c.d."), valueFallback)).as("String(値) は値と同じ").isTrue();
        assertThat(acceptableFallback(byPrefix.get("e.f."), valueFallback)).isTrue();
        assertThat(acceptableFallback(byPrefix.get("g.h."), valueFallback)).as("配列は文言の引数でfallbackではない").isFalse();
        assertThat(scan.unresolved()).hasSize(1).allMatch(entry -> entry.contains("dynamic"));
    }

    /**
     * 連結箇所の台帳。値域は正本から読む。fallbackの理由は「値が無いとき画面に出るもの」を書く。
     */
    private static Map<String, Entry> registry() throws Exception {
        Map<String, Entry> registry = new TreeMap<>();
        // ---- 値域を正本から読む箇所（fallback無し。欠けるとkey名が画面に出る）
        Set<String> dualStates = new TreeSet<>(checkValues("ck_dual_projection_state"));
        dualStates.add("none"); // 提出が無いとき画面部品自身が選ぶkey
        registry.put("lifecycle-dual.js|lifecycle.dual.state.", Entry.domain(dualStates,
                "t_lifecycle_dual_projection.state の CHECK（V195）と画面の none"));
        registry.put("lifecycle-dual.js|lifecycle.dual.decision.", Entry.domain(
                checkValues("ck_dual_confirmation_decision"), "t_lifecycle_dual_confirmation.decision の CHECK（V195）"));
        Set<String> emptyReasons = javaStringAssignments("com/ses/controller/api/EngineerAccountLinkApiController.java",
                "emptyReason");
        emptyReasons.add(jsStringDefault("engineer-account-link.js", "emptyReason"));
        registry.put("engineer-account-link.js|engineer.accountLink.empty.", Entry.domain(emptyReasons,
                "EngineerAccountLinkApiController の emptyReason の代入値と画面の既定値"));
        registry.put("privacy-holds.js|privacyHold.gate.", Entry.domain(enumNames(PrivacyHoldGate.State.values()),
                "PrivacyHoldGate.State（overview.gateState）"));
        registry.put("privacy-holds.js|privacyHold.journal.", Entry.domain(
                enumNames(PrivacyHoldJournal.Availability.values()), "PrivacyHoldJournal.Availability（overview.journalAvailability）"));
        registry.put("privacy-holds.js|privacyHold.prereq.", Entry.domain(holdPrerequisiteCodes(),
                "PrivacyHoldDecisions.evaluate() の REASON_TARGET_TYPES / REASON_MAX_SKEW と"
                        + " PrivacyHoldService の missing.add（画面は最初の '.' を '_' へ置換する）"));
        registry.put("privacy-holds.js|privacyHold.target.", Entry.domain(enumNames(PrivacyHoldTargetType.values()),
                "PrivacyHoldTargetType（hold.targetType・overview.allowedTargetTypes）"));
        registry.put("privacy-holds.js|privacyHold.status.", Entry.domain(checkValues("chk_legal_hold_status"),
                "t_legal_hold.status の CHECK（V190）"));
        registry.put("privacy-holds.js|privacyHold.choice.", Entry.domain(
                jsConstants("privacy-holds.js", "CHOICE_ADD", "CHOICE_ACCEPT"), "privacy-holds.js の CHOICE_ADD / CHOICE_ACCEPT"));
        // #385: データの種類の表示名（catalog の全件は PrivacyDataElementLabelTest が4言語で固定する。
        // 未知の種類は「名称未登録」へfallbackし、内部コードは小さく併記する）
        // 値そのものではなく「名称未登録」の文言へ倒すため、その式を台帳に書く（基線既存: fallback 扱いのままで、
        // 台帳の件数が合った途端に値以外の fallback として落ちていた）。
        registry.put("privacy-holds.js|privacyDataElement.", Entry.fallbackTo(
                "データの種類の表示名。未知の種類は privacyDataElement.unknown へfallbackする（#385）",
                "t('privacyDataElement.unknown')"));
        registry.put("privacy-policies.js|privacyDataElement.", Entry.fallbackTo(
                "データの種類の表示名。未知の種類は privacyDataElement.unknown へfallbackする（#987）",
                "t('privacyDataElement.unknown')"));
        registry.put("privacy-policies.js|privacyPolicy.status.", Entry.domain(
                Set.of("CANDIDATE", "CURRENT", "SUPERSEDED", "REVOKED"),
                "PrivacyPolicyRegistrationService の STATUS_*（m_retention_policy.status。#987）"));
        registry.put("compliance-gate.js|compliance.gate.adoption.state.", Entry.domain(
                Set.of("none", "approved", "rejected", "revoked"), "compliance-gate.js の renderAdoptionDetail"));
        // #1022: 派遣の記録。値域は DispatchRecordServiceImpl の検証とV244のCHECK。旧行の自由な値は値そのものを出す
        registry.put("dispatch-records.js|dispatchRecord.kind.", Entry.domain(
                Set.of("complaints", "trainings", "consultings", "stability"), "DispatchRecordServiceImpl.KINDS"));
        registry.put("dispatch-records.js|dispatchRecord.stage.", Entry.domainWith(
                Set.of("received", "processing"), "苦情の行の段階（受付・処理。画面は小文字にして連結する）", "row.stage"));
        registry.put("dispatch-records.js|dispatchRecord.complaintType.", Entry.domain(
                Set.of("SOURCE", "CLIENT"), "DispatchRecordServiceImpl.COMPLAINT_TYPES"));
        registry.put("dispatch-records.js|dispatchRecord.category.", Entry.domain(
                Set.of("CAREER_PLAN", "SAFETY_HEALTH", "OTHER"), "t_training_history.category の CHECK（V244）"));
        registry.put("dispatch-records.js|dispatchRecord.recordKind.", Entry.domain(
                Set.of("HEARING", "MEASURE"), "t_employment_stability_history.record_kind の CHECK（V244）"));
        registry.put("dispatch-records.js|dispatchRecord.measure.", Entry.domain(
                Set.of("DIRECT_HIRE_REQUEST", "NEW_DISPATCH_DESTINATION", "INDEFINITE_EMPLOYMENT_SOURCE",
                        "CONTINUED_EMPLOYMENT_TRAINING", "PLANNED_INTRODUCTION_DISPATCH", "OTHER_MEASURE"), "t_employment_stability_history.measure_type の CHECK（V244）"));
        registry.put("dispatch-margin.js|dispatchMargin.publication.place.", Entry.domain(
                Set.of("COMPANY_SITE", "JINZAI_SERVICE_SITE", "OTHER", "UNSPECIFIED"),
                "DispatchMarginPublication.PLACE_*（UNSPECIFIEDはV280で移した行だけ）"));
        registry.put("dispatch-margin.js|dispatchMargin.wage.source.", Entry.domain(Set.of("CSV", "MANUAL", "FREEE"),
                "DispatchWageMonthly の SOURCE_*"));
        registry.put("dispatch-report.js|dispatchReport.manual.", Entry.domain(Set.of("allWorkers", "contractingSales", "overseasWorkers",
                "registeredWorkers", "registeredWorkersJune1", "plannedIntroApplications",
                "plannedIntroDispatched", "plannedIntroIntroduced", "plannedIntroHired",
                "specificManufacturingWorkers", "consultationDeskTotal", "consultationDeskInternal",
                "consultationDeskExternal", "consultationDeskConcurrent", "consultationDeskConsultants",
                "trainingCategory", "informationMethod", "informationNote",
                "relatedExcludedRetireeHours"),
                "dispatch-report.js の MANUAL_FIELDS"));
        registry.put("dispatch-records.js|dispatchRecord.band.", Entry.domain(
                Set.of("A", "B", "C"), "t_employment_stability_history.expected_period_band の CHECK（V244）"));
        registry.put("dispatch-records.js|dispatchRecord.event.", Entry.domain(
                Set.of("CREATED", "CORRECTED", "CANCELLED"), "DispatchRecordServiceImpl の EVENT_*"));
        registry.put("document.js|document.disposal.status.", Entry.domain(
                Set.of("PENDING", "APPROVED", "REJECTED", "DISPOSED", "FAILED"),
                "DocumentEligibilityService の REQUEST_*（t_document_disposal_request.status。#986）"));
        registry.put("privacy-holds.js|privacyHold.gateReason.", Entry.fallbackTo(
                "判定できない理由の表示名。未知の理由は privacyHold.gateReason.unknown へfallbackする（#385）",
                "t('privacyHold.gateReason.unknown')"));
        registry.put("privacy-holds.js|privacyHold.subjectType.", Entry.fallback(
                "本人の種別の表示名。未知の種別は種別コードへfallbackする（#385）"));
        registry.put("lifecycle.js|lifecycle.event.type.", Entry.domain(Set.of(
                "CASE_CREATED", "CASE_ON_HOLD", "CASE_RESUMED", "CASE_COMPLETED", "CASE_CANCELLED",
                "TASK_STARTED", "TASK_COMPLETED", "TASK_WAIVED", "TASK_REASSIGNED", "TASK_CORRECTION"),
                "t_lifecycle_event.event_type に書く値（ライフサイクル各serviceのイベント追記。#349）"));
        registry.put("lifecycle.js|lifecycle.event.actorType.", Entry.domain(
                enumNames(com.ses.common.audit.ActorType.values()), "ActorType（イベント台帳の確認主体。#349）"));
        registry.put("lifecycle.js|lifecycle.event.source.", Entry.domain(
                enumNames(com.ses.common.audit.ConfirmationSource.values()), "ConfirmationSource（イベント台帳の確認チャネル。#349）"));
        registry.put("lifecycle.js|lifecycle.event.state.", Entry.domain(Set.of(
                "DRAFT", "ACTIVE", "ON_HOLD", "PENDING", "IN_PROGRESS", "COMPLETED", "WAIVED", "CANCELLED"),
                "案件・タスクのステータス値（イベント台帳の状態遷移。#349）"));
        registry.put("lifecycle.js|lifecycle.event.detail.", Entry.fallback(
                "イベント詳細JSONの項目名。未知の項目は項目名そのものへfallbackする（#349）"));
        registry.put("lifecycle.js|lifecycle.templateType.", Entry.domain(enumNames(LifecycleType.values()),
                "LifecycleType（テンプレート種別の表示名。#348）"));
        registry.put("lifecycle.js|lifecycle.assigneeRule.", Entry.domain(
                new TreeSet<>(LifecycleTemplateServiceImpl.ASSIGNEE_RULES),
                "LifecycleTemplateServiceImpl.ASSIGNEE_RULES（担当ルールの選択肢。#343）"));
        registry.put("lifecycle.js|lifecycle.evidenceType.", Entry.domain(lifecycleEvidenceTypes(),
                "LifecycleTemplateServiceImpl.EVIDENCE_TYPES（テンプレートの保存で許す証跡種別。タスクはテンプレートから写す。"
                        + "RB-POSTLAUNCH B-1）"));
        registry.put("user-security.js|user.security.purposeName.", Entry.domain(
                enumNames(com.ses.service.security.UserActivationPurpose.values()), "UserActivationPurpose（state.activations）"));
        // 基線既存の台帳漏れ（PR #663 本次起因ではない）: 上の purposeName は画面側の改名に台帳が追随しておらず、
        // 次の6箇所は台帳へ未登録だった。値域はいずれも正本から読む（文言は4言語とも既に揃っていた）。
        registry.put("accounting-integration.js|accounting.jobStatus.", Entry.domainWith(
                jsObjectKeys("accounting-integration.js", "", "JOB_STATUS_LABELS"),
                "accounting-integration.js の JOB_STATUS_LABELS（連携ジョブの状態とイベントの INIT。表に無い状態は"
                        + "第2引数で状態コードそのものへfallbackする）",
                "JOB_STATUS_LABELS[code] || code"));
        registry.put("accounting-integration.js|accounting.reconcileCategory.", Entry.domain(
                javaCallArguments("com/ses/service/accounting/impl/AccountingReconciliationServiceImpl.java", "category"),
                "AccountingReconciliationServiceImpl が照合結果へ書く category（未知の種別はコードそのものへfallbackする）"));
        registry.put("attendance-management.js|attendance.sync.provider.", Entry.domainWith(
                configEnumValues("attendance.sync.provider"),
                "SystemConfigServiceImpl の attendance.sync.provider の許可値（AttendanceProvider の source。"
                        + "未設定時は空文字へfallbackする）",
                "status.provider || ''"));
        registry.put("attendance-management.js|attendance.sync.status.", Entry.domainWith(
                Set.of("PENDING", "RUNNING", "SUCCEEDED", "FAILED", "UNKNOWN", "NOT_LINKED", "SKIPPED"),
                "AttendanceSyncServiceImpl の STATUS_* 定数（t_attendance_sync_person.status の値域、V314）",
                "person.status || '-'"));
        registry.put("attendance-management.js|attendance.sync.runStatus.", Entry.domainWith(
                Set.of("PENDING", "RUNNING", "WAITING", "SUCCEEDED", "PARTIAL", "FAILED", "CANCELLED"),
                "AttendanceSyncServiceImpl が t_attendance_sync_run.status へ書く値（V314 の値域に"
                        + "WAITING / PARTIAL / CANCELLED を加えたもの）",
                "run.status || '-'"));
        // BP会社の3箇所は画面の表にある値だけを連結する（表に無い値は連結せず値そのもの・未確認を出す）ため、表自体が値域の正本。
        registry.put("bp-company.js|bpCompany.compliance.", Entry.domainWith(
                jsObjectKeys("bp-company.js", "function bpComplianceLabel", "known"),
                "bp-company.js の bpComplianceLabel の known（法適用判定。第2引数は表の日本語名）", "entry[1]"));
        registry.put("bp-company.js|bpCompany.entityType.", Entry.domainWith(
                jsObjectKeys("bp-company.js", "function bpEntityTypeLabel", "map"),
                "bp-company.js の bpEntityTypeLabel の map（BpCompanySaveDto の entityType の許可値。第2引数は表の日本語名）",
                "map[type]"));
        registry.put("bp-company.js|bpCompany.status.", Entry.domainWith(
                jsObjectKeys("bp-company.js", "function bpStatusLabel", "map"),
                "bp-company.js の bpStatusLabel の map（表に無い状態は連結せず状態コードを出す。第2引数は表の日本語名）",
                "map[status]"));
        // #569: BP会社の口座種別・承認状態、#531: 承認ルートの申請種別（未定義はコードへfallback、
        // 全種別のkeyは ApprovalNotificationServiceTest が4言語で固定）、#536: ポータル管理のアクセスログ。
        // BP会社の区分・状態・法適用、勤怠同期provider、purposeName は上の正本読みの登録と重なるため1件に寄せた。
        registry.put("bp-company.js|bpCompany.negotiation.status.", Entry.domainWith(
                jsObjectKeys("bp-company.js", "function bpNegotiationStatusLabel", "map"),
                "bp-company.js の bpNegotiationStatusLabel の map（BpPriceNegotiation.status の値域"
                        + " REQUESTED/RESPONDED/AGREED/REJECTED。第2引数は表の日本語名、表に無い値は状態コード）",
                "map[status] || status || '-'"));
        registry.put("bp-company.js|bpCompany.bankAccount.type.", Entry.domainWith(
                Set.of("ORDINARY", "CURRENT"),
                "bpBankAccountTypeLabel の map（#569）", "map[accountType]"));
        registry.put("bp-company.js|bpCompany.bankAccount.approval.", Entry.domainWith(
                Set.of("PENDING", "APPROVED", "REJECTED"),
                "bpBankApprovalLabel の map（#569）", "map[approvalStatus]"));
        registry.put("approval-routes.js|approval.requestType.", Entry.fallback(
                "申請種別の表示名。未定義の種別は種別コードへfallbackする（#531）"));
        // #536: ポータル管理のアクセスログの操作・対象種別・組織種別の表示名。値は portal の各APIが記録する固定値
        // （PortalCustomerApiController / PortalBpApiController の audit 呼出し）で、未定義の値は値そのものへfallbackする
        registry.put("portal-admin.js|portalAdmin.logs.action.", Entry.domain(Set.of(
                "DOWNLOAD_QUOTATION", "DOWNLOAD_SALES_ORDER", "DOWNLOAD_CONTRACT", "ACCEPT", "REJECT",
                "DOWNLOAD_ACCEPTANCE", "DOWNLOAD_INVOICE", "INVOICE_REGISTER", "CONFIRM_RECEIPT", "SUBMIT",
                "DOWNLOAD_SUBMISSION", "BANK_REQUEST", "DOWNLOAD_BP_ORDER",
                "ACKNOWLEDGE_BP_ORDER", "UPLOAD_BP_ORDER_ACK"), "portal APIのaudit操作（#536）"));
        registry.put("portal-admin.js|portalAdmin.logs.targetType.", Entry.domain(Set.of(
                "QUOTATION", "SALES_ORDER", "CONTRACT", "ACCEPTANCE", "INVOICE", "BP_PAYMENT", "BP_BANK_ACCOUNT", "BP_ORDER"),
                "portal APIのaudit対象種別（#536）"));
        registry.put("portal-admin.js|portalAdmin.logs.orgType.", Entry.domain(Set.of("CUSTOMER", "BP"),
                "PortalAdminServiceImpl.ORG_TYPES（#536）"));
        // #1612: 決算・固定資産の画面
        registry.put("gl-year-end.js|gl.ye.js.cat.", Entry.domain(Set.of(
                "TAXABLE_SALES", "SALES_REFUND", "EXEMPT_EXPORT", "NON_TAXABLE", "TAXABLE_PURCHASE",
                "PURCHASE_REFUND", "OUT_OF_SCOPE"),
                "GlConsumptionTaxCalculator が読む税区分の分類（画面の TAX_CATEGORIES と同じ）"));
        registry.put("gl-year-end.js|gl.ye.js.eq.", Entry.domain(Set.of(
                "EQ_BS_BALANCE", "EQ_PL_SCE_NET_INCOME", "EQ_SCE_BS_EQUITY", "EQ_PRIOR_CLOSING_EQUALS_OPENING"),
                "GlYearEndServiceImpl.validateEquations の code"));
        registry.put("gl-year-end.js|gl.ye.js.eqDetail.", Entry.domain(Set.of(
                "FIRST_PERIOD", "PREV_NOT_CARRIED", "PREV_PROVISIONAL"),
                "GlYearEndServiceImpl.validateEquations の detailCode"));
        registry.put("gl-year-end.js|gl.ye.js.st.", Entry.domain(Set.of(
                "currentAssets", "fixedAssets", "deferredAssets", "totalAssets", "currentLiabilities",
                "fixedLiabilities", "totalLiabilities", "equity", "totalLiabilitiesAndEquity", "revenue",
                "costOfSales", "grossProfit", "sga", "sgaShort", "operatingIncome",
                "nonOpIncome", "nonOpExpense", "ordinaryIncome", "extraIncome", "extraExpense",
                "beforeTax", "incomeTax", "netIncome"),
                "決算書の区分と合計（画面の renderRowsTable に渡す key）"));
        registry.put("gl-year-end.js|gl.ye.js.sce.", Entry.domain(Set.of(
                "OPENING", "ISSUED", "DIVIDEND", "NET_INCOME", "OTHER",
                "TOTAL_CHANGE", "ENDING"),
                "GlYearEndDtos.EquityChangeRow の code"));
        registry.put("gl-year-end.js|gl.ye.js.reason.", Entry.domain(Set.of(
                "both", "over500m", "under95"),
                "全額控除の対象外の理由（画面の ineligibleReason）"));
        registry.put("gl-fixed-assets.js|gl.fa.js.beppyo.", Entry.domain(Set.of(
                "16_1_SL", "16_2_DB", "16_6_DEF", "16_7_SME", "16_8_LUMP"),
                "GlFixedAssetServiceImpl の別表16の区分"));
        registry.put("gl-fixed-assets.js|gl.fa.js.option.", Entry.domain(Set.of(
                "DEFERRED_ARBITRARY", "EXPENSE_DEFERRED", "EXPENSE", "LUMP_SUM_3Y", "NORMAL_SL",
                "NORMAL_DB", "SME_IMMEDIATE"),
                "GlDepreciationCalculator の treatmentCode（画面の optionKey）"));
        registry.put("gl-fixed-assets.js|gl.fa.js.optionNote.", Entry.domain(Set.of(
                "DEFERRED_ARBITRARY", "EXPENSE_DEFERRED", "EXPENSE", "LUMP_SUM_3Y", "NORMAL_SL",
                "NORMAL_DB"),
                "画面の optionKey（少額特例は別の key で出す）"));
        // #603: 会計連携の種別・状態・対象は表示名キーで翻訳する（CUSTOMER等の旧種別含む）
        registry.put("accounting-integration.js|accounting.objectType.", Entry.domainWith(Set.of(
                "CUSTOMER_PARTNER", "CUSTOMER", "BP_PARTNER", "ACCOUNT_SALES", "ACCOUNT_PURCHASE",
                "ACCOUNT_EXPENSE", "ACCOUNT_OUTSOURCING", "TAX_SALES_10", "TAX_SALES_8", "TAX_SALES_0",
                "TAX_PURCHASE_10", "TAX_EXPENSE_10", "SECTION", "COST_CENTER",
                "TAX_PURCHASE_8", "TAX_PURCHASE_0", "TAX_PURCHASE_10_T80", "TAX_PURCHASE_10_T70", "TAX_PURCHASE_10_T50", "TAX_PURCHASE_10_T30",
                "ACCOUNT_BANK_FEE", "TAX_BANK_FEE"),
                "AccountingMappingType＋旧種別CUSTOMER", "OBJECT_TYPE_LABELS[code] || code"));
        registry.put("accounting-integration.js|accounting.jobType.", Entry.domainWith(Set.of(
                "SALES_INVOICE_SYNC", "INVOICE_EXPORT", "SALES_INVOICE_CANCEL", "BP_PURCHASE_SYNC",
                "PURCHASE_DEAL_SYNC", "EXPENSE_DEAL_SYNC", "PAYMENT_SYNC", "DEPOSIT_RECONCILE_SYNC"),
                "accounting-integration.js の JOB_TYPE_LABELS", "JOB_TYPE_LABELS[code] || code"));
        registry.put("accounting-integration.js|accounting.targetType.", Entry.domainWith(Set.of(
                "INVOICE", "BP_PAYMENT", "EXPENSE", "EXPENSE_REQUEST", "DEPOSIT", "BANK_DEPOSIT"),
                "accounting-integration.js の TARGET_TYPE_LABELS",
                "TARGET_TYPE_LABELS[targetType] || targetType"));
        // ジョブ状態と照合種別は上の正本読み（JOB_STATUS_LABELS／照合サービスの category）の登録が正本。

        // #823: 発行法人プロフィールの帳票種別ごとの既定備考ラベル（ISSUER_FORM_TYPES）
        registry.put("gl-etax.js|gl.etax.detail.", Entry.domain(
                com.ses.service.gl.etax.GlEtaxStatementService.DETAIL_TYPES, "GlEtaxStatementService.DETAIL_TYPES（#1577）"));
        registry.put("gl-eltax.js|gl.eltax.type.", Entry.domain(
                Set.of("1", "2", "3", "4", "5", "6"), "償却資産の種類1〜6（#1580）"));
        registry.put("gl-fixed-assets.js|gl.eltax.declaration.", Entry.domain(
                Set.of("DEFAULT", "INCLUDE", "EXCLUDE"), "償却資産申告の初期値・出す・出さない（#1580）"));
        registry.put("gl-etax-details.js|gl.etax.rowStatus.", Entry.domain(
                Arrays.stream(com.ses.service.gl.etax.HoiBuilder.Status.values()).map(Enum::name)
                        .collect(java.util.stream.Collectors.toSet()), "HoiBuilder.Status（#1578）"));
        registry.put("gl-switch.js|gl.switch.status.", Entry.domain(
                Set.of("PREPARING", "SWITCHED", "REVERTED", "NOT_SWITCHED"),
                "GlLedgerSwitchService の切り替え状態（#1574 段8。NOT_SWITCHED は画面側の既定値）"));
        registry.put("issuer-profile.js|issuerProfile.remarks.", Entry.domain(
                Set.of("INVOICE", "QUOTATION", "SALES_ORDER", "TIMESHEET"),
                "issuer-profile.js の ISSUER_FORM_TYPES（#823）"));

        // #830: スキルカテゴリ選択肢の表示名。値は engineer-detail.js の SKILL_CATEGORIES を
        // 対応表で写したもの（表に無いカテゴリは other へ倒す）ため、対応表の値が値域の正本。
        registry.put("engineer-detail.js|skill.category.", Entry.domain(
                Set.of("language", "framework", "database", "cloud", "os", "tool", "other"),
                "engineer-detail.js の SKILL_CATEGORIES 対応表（#830）"));

        // 面談・労働条件・カレンダー（#1254〜#1259）: 値域は各serviceの検証値とbundleのkey
        registry.put("interview.js|interview.kind.", Entry.domain(
                Set.of("CLIENT_MEETING", "WORKPLACE_VISIT", "RECRUIT_INTERVIEW", "ONE_ON_ONE"),
                "InterviewServiceImpl.KINDS"));
        registry.put("interview.js|interview.status.", Entry.domain(
                Set.of("ADJUSTING", "CONFIRMED", "DONE", "CANCELLED", "NO_SHOW"),
                "InterviewServiceImpl.STATUSES"));
        // #1563: 操作成功の知らせ。値は interview/list.html の data-action。
        registry.put("interview.js|interview.done.", Entry.domain(
                Set.of("confirm", "reschedule", "complete", "no-show", "cancel"),
                "interview/list.html の data-action（#1563）"));
        // 本人の面談予定（/my/interviews）: 同じ値域を本人画面でも使う
        registry.put("my-interviews.js|interview.kind.", Entry.domain(
                Set.of("CLIENT_MEETING", "WORKPLACE_VISIT", "RECRUIT_INTERVIEW", "ONE_ON_ONE"),
                "InterviewServiceImpl.KINDS"));
        registry.put("my-interviews.js|interview.status.", Entry.domain(
                Set.of("ADJUSTING", "CONFIRMED", "DONE", "CANCELLED", "NO_SHOW"),
                "InterviewServiceImpl.STATUSES"));
        registry.put("my-interviews.js|interview.locationType.", Entry.domain(
                Set.of("ONSITE", "ONLINE", "PHONE"),
                "InterviewServiceImpl.LOCATION_TYPES"));
        registry.put("labor-condition.js|laborCondition.reason.", Entry.domain(
                Set.of("HIRE", "RENEWAL", "CHANGE", "INDEFINITE_CONVERSION", "MIGRATION"),
                "LaborCondition の revisionReason（labor-condition/card.html の選択肢）"));
        registry.put("labor-condition.js|laborCondition.term.", Entry.domainWith(
                Set.of("INDEFINITE", "FIXED_TERM"), "LaborCondition.TERM_*", "item.termType || ''"));
        registry.put("labor-contract-deadlines.js|laborDeadline.decision.", Entry.domain(
                Set.of("RENEW", "NOT_RENEW", "UNDER_REVIEW"),
                "LaborDeadlineServiceImpl.saveDecision の decision 検証値"));
        registry.put("profile-calendar.js|calendar.status.", Entry.domain(
                Set.of("CONNECTED", "DISCONNECTED", "RECONNECT_REQUIRED", "ERROR"),
                "UserCalendarConnection.status（CalendarConnectionServiceImpl）"));

        // 健康（#1260〜#1263）: 値域は画面の定数、HealthServiceImpl・HealthRules が返す値、アクセス記録の区分
        registry.put("health.js|health.checkupType.", Entry.domain(
                Set.of("PERIODIC", "HIRE", "SPECIFIC", "OVERSEAS_BEFORE", "OVERSEAS_AFTER"),
                "HealthServiceImpl の checkupType（health.js の CHECKUP_TYPES）"));
        registry.put("health.js|health.checkupStatus.", Entry.domain(
                Set.of("UNBOOKED", "BOOKED", "TAKEN", "RESULT_RECEIVED", "COMPLETED", "EXCLUDED"),
                "HealthServiceImpl の健診の状態（health.js の CHECKUP_STATUSES）"));
        registry.put("health.js|health.interviewStatus.", Entry.domain(
                Set.of("BEFORE_NOTICE", "NOTIFIED", "REQUESTED", "DECLINED", "SCHEDULED", "IMPLEMENTED", "OPINION_HEARD", "MEASURED"),
                "HealthServiceImpl.deriveInterviewStatus"));
        registry.put("health.js|health.trigger.", Entry.domain(
                Set.of("LONG_HOURS", "STRESS_CHECK"),
                "DoctorInterview.triggerType"));
        registry.put("health.js|health.submission.", Entry.domain(
                Set.of("PENDING", "CONFIRMED", "REJECTED"),
                "t_health_checkup.submitted_status"));
        registry.put("health.js|health.yesNo.", Entry.domain(
                Set.of("0", "1"),
                "0/1 のフラグ"));
        registry.put("health-profile.js|health.checkupType.", Entry.domain(
                Set.of("PERIODIC", "HIRE", "SPECIFIC", "OVERSEAS_BEFORE", "OVERSEAS_AFTER"),
                "HealthServiceImpl の checkupType（health.js の CHECKUP_TYPES）"));
        registry.put("health-profile.js|health.checkupStatus.", Entry.domain(
                Set.of("UNBOOKED", "BOOKED", "TAKEN", "RESULT_RECEIVED", "COMPLETED", "EXCLUDED"),
                "HealthServiceImpl の健診の状態（health.js の CHECKUP_STATUSES）"));
        registry.put("health-profile.js|health.interviewStatus.", Entry.domain(
                Set.of("BEFORE_NOTICE", "NOTIFIED", "REQUESTED", "DECLINED", "SCHEDULED", "IMPLEMENTED", "OPINION_HEARD", "MEASURED"),
                "HealthServiceImpl.deriveInterviewStatus"));
        registry.put("health-profile.js|health.trigger.", Entry.domain(
                Set.of("LONG_HOURS", "STRESS_CHECK"),
                "DoctorInterview.triggerType"));
        registry.put("health-profile.js|health.submission.", Entry.domain(
                Set.of("PENDING", "CONFIRMED", "REJECTED"),
                "t_health_checkup.submitted_status"));
        registry.put("health-profile.js|health.yesNo.", Entry.domain(
                Set.of("0", "1"),
                "0/1 のフラグ"));
        registry.put("health.js|health.eligibility.", Entry.domain(
                Set.of("ELIGIBLE", "INELIGIBLE"),
                "HealthServiceImpl の対象判定"));
        registry.put("health.js|health.reason.", Entry.domain(
                Set.of("NO_WORKER", "RETIRED", "NOT_SPECIFIC_WORK", "EMPLOYMENT_UNDER_1_YEAR", "EMPLOYMENT_UNDER_6_MONTHS", "HOURS_UNKNOWN", "ELIGIBLE", "RECOMMENDED_HALF_OR_MORE", "HOURS_UNDER_HALF", "OVERRIDE_ELIGIBLE", "OVERRIDE_INELIGIBLE", "HIRE_RECENT", "HIRE_NOT_RECENT", "HIRE_DATE_UNKNOWN", "HIRE_JUST_BEFORE", "HIRE_AFTER_FISCAL_YEAR"),
                "HealthRules の Eligibility.reason"));
        registry.put("health.js|health.item.", Entry.domain(
                Set.of("HISTORY", "SYMPTOMS", "BODY", "CHEST_XRAY", "SPUTUM", "BLOOD_PRESSURE",
                        "ANEMIA", "LIVER", "LIPID", "GLUCOSE", "CREATININE", "URINE", "ECG"),
                "m_health_checkup_item.item_code（V273）"));
        registry.put("health.js|health.itemStatus.", Entry.domain(
                Set.of("DONE", "OMITTED_BY_DOCTOR", "SUBSTITUTED"),
                "HealthServiceImpl の項目の実施状況"));
        registry.put("health.js|health.obligation.", Entry.domain(
                Set.of("MANDATORY", "EFFORT", "UNKNOWN"),
                "HealthRules の実施義務"));
        registry.put("health.js|health.recordKind.", Entry.domain(
                Set.of("CHECKUP", "DOCTOR_INTERVIEW", "STRESS_CHECK", "ACCESS_LOG"),
                "HealthServiceImpl の保存期間の種類"));
        registry.put("health.js|health.roundStatus.", Entry.domain(
                Set.of("PLANNING", "IN_PROGRESS", "FINISHED"),
                "HealthServiceImpl の回の状態"));
        registry.put("health.js|health.stressStep.", Entry.domain(
                Set.of("POLICY_NOTIFIED", "OPINION_HEARD", "RULE_NOTIFIED", "VENDOR_AND_IMPLEMENTER"),
                "HealthServiceImpl.missingStressSteps"));
        registry.put("health.js|health.workerType.", Entry.domain(
                Set.of("ENGINEER", "USER"),
                "HealthWorker.workerType"));
        registry.put("health.js|health.override.", Entry.domain(
                Set.of("Checkup", "Stress", "Specific"),
                "health.js の判定の上書きの3種類"));
        registry.put("health-profile.js|health.accessCategory.", Entry.domain(
                Set.of("WORKER", "CHECKUP", "DOCTOR_INTERVIEW", "STRESS_CHECK", "GROUP_ANALYSIS", "POLICY", "STRESS_RULE"),
                "HealthServiceImpl.logAccess の区分"));
        registry.put("health-profile.js|health.accessAction.", Entry.domain(
                Set.of("VIEW", "DOWNLOAD"),
                "HealthServiceImpl.logAccess の操作"));

        registry.put("interview.js|interview.subjectType.", Entry.domain(
                Set.of("PROPOSAL", "CANDIDATE", "ONE_ON_ONE"),
                "InterviewServiceImpl.SUBJECT_TYPES"));
        registry.put("interview.js|interview.slotStatus.", Entry.domain(
                Set.of("CANDIDATE", "CONFIRMED", "DECLINED"),
                "InterviewServiceImpl の候補日の状態"));
        registry.put("interview.js|interview.mailStatus.", Entry.domain(
                Set.of("QUEUED", "SENT", "FAILED", "DRY_RUN"),
                "t_mail_delivery.status"));
        registry.put("labor-condition.js|laborNotice.form.", Entry.domain(
                Set.of("GENERAL", "DISPATCH"),
                "LaborNoticeServiceImpl.resolveFormType"));
        registry.put("labor-condition.js|laborNotice.method.", Entry.domain(
                Set.of("PAPER", "EMAIL", "PORTAL"),
                "LaborNoticeServiceImpl.METHODS"));
        // 項目名の一覧（changedFields は台帳の全項目）は項目名そのものへ fallback する
        registry.put("labor-condition.js|laborCondition.", Entry.fallback(
                "労働条件の項目名（changedFields・dispatchDifferences）。表示名の無い項目は項目名そのものへfallbackする"));
        // 派遣の雇用条件カードでも食い違う項目を項目名で出す（#1330）
        registry.put("engineer-dispatch-employment.js|laborCondition.", Entry.domain(
                Set.of("termType", "contractStartDate", "contractEndDate",
                        "continuousStartDate", "salaryRaiseFlag", "bonusFlag",
                        "retirementAllowanceFlag"),
                "LaborConditionServiceImpl.dispatchDifferences の項目code"));

        // ---- 値域を台帳で持たない箇所（第2引数で値そのものへfallbackする。keyが欠けると訳されない値が出るが、key名は出ない）
        String statusFallback = "DBの状態名（日本語の値）へfallbackする。状態名の訳の網羅は本testの範囲外";
        registry.put("ai.js|ai.matching.breakdown.", Entry.domain(Set.of("must", "nice", "price", "date"),
                "RuleMatchingEngine.breakdown の code（#1849）"));
        registry.put("ai-matching.js|ai.matching.breakdown.", Entry.domain(Set.of("must", "nice", "price", "date"),
                "RuleMatchingEngine.breakdown の code（#1849）"));
        registry.put("project.js|customer.commercialFlow.", Entry.domain(
                Set.of("prime", "primary", "secondary", "other"), "project.js の商流の候補（#1827）"));
        registry.put("ai-evaluation.js|ai.evaluation.useCase.", Entry.fallback("use case のcodeへfallbackする"));
        registry.put("ai-evaluation.js|ai.evaluation.field.", Entry.fallbackTo("metrics のkeyの末尾要素へfallbackする",
                "key.split('.').pop()"));
        registry.put("contract-compliance.js|doc.title.", Entry.fallback("文書種別のcodeへfallbackする"));
        // #827: BP注文書の状態・交付・受領・警告・未定事項field（値域は BpOrderServiceImpl / BP_ORDER_UNDECIDED_FIELDS）
        registry.put("contract-compliance.js|bpOrder.status.", Entry.domainWith(
                Set.of("ISSUED", "SUPERSEDED"), "t_bp_order.status（#827）", "o.status || ''"));
        registry.put("contract-compliance.js|bpOrder.delivery.", Entry.domain(
                Set.of("PORTAL", "DOWNLOAD"), "t_bp_order.delivery_method（#827）"));
        registry.put("contract-compliance.js|bpOrder.ack.", Entry.domain(
                Set.of("PORTAL", "UPLOAD"), "t_bp_order.ack_method（#827）"));
        registry.put("contract-compliance.js|bpOrder.warning.", Entry.domain(
                Set.of("UNCHECKED_COMPLIANCE_APPLICABILITY"),
                "BpComplianceServiceImpl の WARNING finding code（#827）"));
        registry.put("contract-compliance.js|bpOrder.undecided.field.", Entry.domainWith(
                Set.of("contractDate", "period", "jobDescription", "workLocation", "inspectionDueDate",
                        "paymentMethod", "costPrice", "paymentDay", "terms", "paymentDueDate"),
                "contract-compliance.js の BP_ORDER_UNDECIDED_FIELDS（#827）",
                "entry ? entry.fallback : field"));
        registry.put("engineer-change-requests.js|changeRequest.type.", Entry.fallback("申請種別のcodeへfallbackする"));
        registry.put("expense-management.js|expense.status.", Entry.fallback(statusFallback));
        registry.put("invoice.js|invoice.status.", Entry.fallback(statusFallback));
        registry.put("invoice.js|invoice.bulkSend.status.", Entry.domain(
                Set.of("REQUESTED", "SKIPPED", "FAILED"), "InvoiceBulkSendDtos.ResultRow.status（#1867）"));
        registry.put("my-expenses.js|my.expense.status.", Entry.fallback(statusFallback));
        registry.put("my-payroll.js|my.payroll.calcStatus.", Entry.fallback("freeeの計算状態のcodeへfallbackする"));
        registry.put("my-payroll.js|my.payroll.category.", Entry.fallback("給与明細の区分のcodeへfallbackする"));
        registry.put("payroll.js|payroll.category.", Entry.fallback("給与明細の区分のcodeへfallbackする"));
        registry.put("my-profile.js|my.changeRequest.career.", Entry.fallbackTo("入力欄のplaceholder文言へfallbackする",
                "ph"));
        registry.put("my-timesheet.js|workRecord.status.", Entry.fallback(statusFallback));
        registry.put("quotation.js|quotation.status.", Entry.fallback(statusFallback));
        registry.put("work-record.js|workRecord.status.", Entry.fallback(statusFallback));
        // #597: 月次締め明細の実績・検収状態も同じ表示名キーで翻訳する
        registry.put("monthly-closing.js|workRecord.status.", Entry.fallback(statusFallback));
        registry.put("monthly-closing.js|acceptance.status.", Entry.fallback(statusFallback));
        // PR #1110（#1080・#1091・#1235ほか）で増えた連結。第2引数が値そのものでないものはその式を書く。
        registry.put("asset-accounts.js|asset.accounts.seatStatus.", Entry.domainWith(
                Set.of("ACTIVE", "RELEASED"), "LicenseAssignment.status（ACTIVE / RELEASED）",
                "a.status || '-'"));
        registry.put("compliance-gate.js|compliance.gate.verification.field.", Entry.domainWith(
                Set.of("mapping", "submittedReview", "subject", "reviewerType", "method", "source", "evidence"),
                "compliance-gate.js の missingFields の項目名（第2引数は表の日本語名）", "field[2]"));
        registry.put("compliance-gate.js|compliance.gate.history.", Entry.domainWith(
                Set.of("occurredAt", "category", "action", "actor", "detail"),
                "compliance-gate.js の履歴表の列名（第2引数は表の日本語名）", "fallbacks[key]"));
        registry.put("contract-compliance.js|compliance.finding.missingWorkerItem.", Entry.domainWith(
                Set.of("WORKER_NAME", "GENDER", "DISPATCH_START", "BIRTH_DATE", "EMPLOYMENT",
                        "EMPLOYMENT_TERM_TYPE", "EMPLOYMENT_START_DATE", "EMPLOYMENT_END_DATE"),
                "contract-compliance.js の itemFallbacks（#1080。未知のコードはコードそのものへfallbackする）",
                "itemFallbacks[itemCode] || itemCode"));
        registry.put("contract-compliance.js|compliance.finding.clientNoticeChange.", Entry.domainWith(
                Set.of("EMPLOYMENT_TERM", "AGE_OVER_60"),
                "WorkerSnapshotAssembler.clientNoticeChanges", "changeFallbacks[itemCode] || itemCode"));
        registry.put("contract-compliance.js|cpp.limitation.exemptionLabel.", Entry.domain(
                Set.of("INDEFINITE_EMPLOYMENT", "AGE_60_OR_OVER", "FIXED_TERM_PROJECT",
                        "LOW_FREQUENCY_WORK", "CHILDCARE_CARE_LEAVE_SUBSTITUTE"),
                "contract-compliance.js の exemptionLabel の known（#1235。未知コードは連結しない）"));
        registry.put("my-treatment-statements.js|doc.title.", Entry.domain(
                Set.of("HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT",
                        "EMPLOYMENT_CONDITIONS_STATEMENT"),
                "ComplianceDocumentServiceImpl.MY_DOCUMENT_TYPES（#1091。未知の種別は種別コードへfallbackする）"));
        registry.put("engineer-dispatch-employment.js|cpp.document.method.", Entry.domain(
                Set.of("EMAIL", "FAX", "PORTAL", "PAPER", "OTHER"),
                "ComplianceDocumentServiceImpl.DELIVERY_METHODS（#1735。明示書の渡し方の選択肢）"));
        registry.put("my-treatment-statements.js|cpp.document.method.", Entry.domain(
                Set.of("EMAIL", "FAX", "PORTAL", "PAPER", "OTHER"),
                "ComplianceDocumentServiceImpl.DELIVERY_METHODS（未知の方法は方法コードへfallbackする）"));
        return registry;
    }

    // ---------------------------------------------------------------- scan

    private static Scan scan() throws IOException {
        List<Site> sites = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        try (Stream<Path> files = Files.list(MODULES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".js")).sorted().toList()) {
                Scan scan = scanFile(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
                sites.addAll(scan.sites());
                unresolved.addAll(scan.unresolved());
            }
        }
        return new Scan(sites, unresolved);
    }

    /** 別名関数（t を呼ぶ小さな関数）。key を渡す引数の位置、接頭辞の連結なら値の引数、関数の中の第2引数。 */
    private record Alias(String name, List<String> params, int keyIndex, String valueParam, String fallback) {
    }

    private static Scan scanFile(String name, String code) {
        List<Site> sites = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        Map<String, String> constants = new TreeMap<>();
        Matcher constant = PREFIX_CONSTANT.matcher(code);
        while (constant.find()) {
            constants.put(constant.group(1), constant.group(3));
        }

        List<Alias> aliases = new ArrayList<>();
        Set<Integer> aliasInternalCalls = new HashSet<>();
        for (Pattern definition : ALIAS_DEFINITIONS) {
            Matcher matcher = definition.matcher(code);
            while (matcher.find()) {
                String alias = matcher.group(1);
                if ("t".equals(alias)) {
                    continue; // t( の呼出しは直接走査する
                }
                List<String> params = new ArrayList<>();
                for (String param : matcher.group(2).split(",")) {
                    String cleaned = param.replaceAll("=.*$", "").replace("...", "").trim();
                    if (!cleaned.isEmpty()) {
                        params.add(cleaned);
                    }
                }
                int bodyStart = matcher.end();
                int bodyEnd;
                if (code.charAt(bodyStart - 1) == '{') {
                    bodyEnd = matchingWithin(code, bodyStart - 1);
                } else {
                    bodyStart = skipSpaces(code, bodyStart);
                    if (bodyStart < code.length() && code.charAt(bodyStart) == '{') {
                        bodyEnd = matchingWithin(code, bodyStart);
                        bodyStart++;
                    } else {
                        bodyEnd = code.indexOf('\n', bodyStart);
                        bodyEnd = bodyEnd < 0 ? code.length() : bodyEnd;
                    }
                }
                if (bodyEnd < 0) {
                    continue; // 本体が長い（別名の小さな関数ではない）
                }
                String body = code.substring(bodyStart, bodyEnd);
                Matcher call = T_CALL.matcher(body);
                while (call.find()) {
                    List<String> args = arguments(body, call.end() - 1);
                    if (args == null || args.isEmpty()) {
                        continue;
                    }
                    String key = args.get(0);
                    String fallback = args.size() > 1 ? args.get(1) : null;
                    Matcher concat = IDENTIFIER_PREFIX.matcher(key);
                    if (params.contains(key)) {
                        aliases.add(new Alias(alias, params, params.indexOf(key), null, fallback));
                        aliasInternalCalls.add(bodyStart + call.start());
                    } else if (concat.matches() && params.contains(concat.group(1))
                            && params.contains(concat.group(2).trim())) {
                        aliases.add(new Alias(alias, params, params.indexOf(concat.group(1)), concat.group(2).trim(),
                                fallback));
                        aliasInternalCalls.add(bodyStart + call.start());
                    }
                }
            }
        }

        Matcher call = T_CALL.matcher(code);
        while (call.find()) {
            if (aliasInternalCalls.contains(call.start())) {
                continue;
            }
            List<String> args = arguments(code, call.end() - 1);
            if (args == null) {
                unresolved.add(name + ":" + line(code, call.start()) + " 括弧が閉じていない呼出し");
                continue;
            }
            analyzeKey(name, code, call.start(), args.isEmpty() ? "" : args.get(0),
                    args.size() > 1 ? args.get(1) : null, null, constants, sites, unresolved);
        }

        for (Alias alias : aliases) {
            Matcher use = Pattern.compile("(?<![\\w$])" + Pattern.quote(alias.name()) + "\\s*\\(").matcher(code);
            while (use.find()) {
                int open = use.end() - 1;
                int close = matchingParen(code, open);
                if (close < 0) {
                    continue;
                }
                int next = skipSpaces(code, close + 1);
                if (code.startsWith("=>", next) || (next < code.length() && code.charAt(next) == '{')) {
                    continue; // 定義（function name(...) { / name = (...) => / name(...) {）は呼出しではない
                }
                List<String> args = arguments(code, open);
                if (args == null || args.size() <= alias.keyIndex()) {
                    continue;
                }
                String argument = args.get(alias.keyIndex());
                String fallback = substitute(alias.fallback(), alias.params(), args);
                if (alias.valueParam() == null) {
                    analyzeKey(name, code, use.start(), argument, fallback, alias.name(), constants, sites, unresolved);
                    continue;
                }
                int valueIndex = alias.params().indexOf(alias.valueParam());
                String operand = valueIndex < args.size() ? args.get(valueIndex) : "undefined";
                Matcher literal = PREFIX_LITERAL.matcher(argument);
                String prefix = literal.matches() ? literal.group(2) : constants.get(argument);
                if (prefix == null) {
                    unresolved.add(name + ":" + line(code, use.start()) + " " + alias.name() + "(" + argument + ", ...)");
                } else {
                    sites.add(new Site(name, prefix, operand, fallback, false, alias.name(), line(code, use.start())));
                }
            }
        }
        return new Scan(sites, unresolved);
    }

    /** key の引数を読み、連結なら台帳の箇所に、接頭辞を解決できない連結なら unresolved に足す。 */
    private static void analyzeKey(String name, String code, int offset, String key, String fallback, String via,
                                   Map<String, String> constants, List<Site> sites, List<String> unresolved) {
        int line = line(code, offset);
        Matcher template = TEMPLATE_KEY.matcher(key);
        if (template.matches()) {
            sites.add(new Site(name, template.group(1), null, null, true, via, line));
            return;
        }
        Matcher literal = LITERAL_PREFIX.matcher(key);
        if (literal.matches()) {
            sites.add(new Site(name, literal.group(2), literal.group(3).trim(), fallback, false, via, line));
            return;
        }
        Matcher identifier = IDENTIFIER_PREFIX.matcher(key);
        if (identifier.matches() && constants.containsKey(identifier.group(1))) {
            sites.add(new Site(name, constants.get(identifier.group(1)), identifier.group(2).trim(), fallback, false,
                    via, line));
            return;
        }
        if (hasTopLevelPlus(key)) {
            unresolved.add(name + ":" + line + " " + key.replaceAll("\\s+", " "));
        }
    }

    /** fallback が値そのもの（String(値)・括弧は同じ）か、台帳に書いた式か。配列（文言の引数）は fallback ではない。 */
    private static boolean acceptableFallback(Site site, Entry entry) {
        String fallback = normalize(site.fallback());
        if (fallback.startsWith("[")) {
            return false;
        }
        return fallback.equals(normalize(site.operand()))
                || (entry.expectedFallback() != null && fallback.equals(normalize(entry.expectedFallback())));
    }

    /** 空白を除き、全体を囲む括弧と String(...) を外す。 */
    private static String normalize(String expression) {
        if (expression == null) {
            return "";
        }
        String value = expression.replaceAll("\\s+", "");
        while (true) {
            if (value.startsWith("String(") && matchingParen(value, 6) == value.length() - 1) {
                value = value.substring(7, value.length() - 1);
            } else if (value.startsWith("(") && matchingParen(value, 0) == value.length() - 1) {
                value = value.substring(1, value.length() - 1);
            } else {
                return value;
            }
        }
    }

    /** 別名の中の式の引数名を、呼出しの実引数（括弧付き）へ置き換える。 */
    private static String substitute(String template, List<String> params, List<String> args) {
        if (template == null) {
            return null;
        }
        Matcher matcher = IDENTIFIER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            int index = params.indexOf(matcher.group());
            String replacement = index >= 0 && index < args.size() ? "(" + args.get(index) + ")" : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 呼出しの実引数（最上位の , で区切る。文字列・括弧の中の , は区切らない）。括弧が閉じなければ null。 */
    private static List<String> arguments(String code, int open) {
        int close = matchingParen(code, open);
        if (close < 0) {
            return null;
        }
        List<String> args = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = open + 1;
        for (int i = open + 1; i < close; i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                args.add(code.substring(start, i).trim());
                start = i + 1;
            }
        }
        String last = code.substring(start, close).trim();
        if (!last.isEmpty() || !args.isEmpty()) {
            args.add(last);
        }
        return args;
    }

    private static boolean hasTopLevelPlus(String expression) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == '+' && depth == 0) {
                return true;
            }
        }
        return false;
    }

    /** 対応する閉じ括弧（( [ {）の位置。閉じなければ -1。文字列の中の括弧は数えない。 */
    private static int matchingParen(String code, int open) {
        char opening = code.charAt(open);
        char closing = opening == '(' ? ')' : opening == '[' ? ']' : '}';
        int depth = 0;
        char quote = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == opening) {
                depth++;
            } else if (c == closing && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** 別名の本体（{@link #ALIAS_BODY_LIMIT} 文字以内で閉じるもの）の閉じ括弧の位置。閉じなければ -1。 */
    private static int matchingWithin(String code, int open) {
        return matchingParen(code.substring(0, Math.min(code.length(), open + ALIAS_BODY_LIMIT)), open);
    }

    private static int skipSpaces(String code, int index) {
        while (index < code.length() && Character.isWhitespace(code.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int line(String code, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    // ---------------------------------------------------------------- 値域の正本

    /** migration の CHECK 制約 {@code CONSTRAINT name CHECK (col IN (...))} の値（最も新しい定義）。 */
    private static Set<String> checkValues(String constraint) throws IOException {
        Pattern definition = Pattern.compile("CONSTRAINT\\s+" + constraint + "\\s+CHECK\\s*\\(\\s*`?\\w+`?\\s+IN\\s*\\(([^)]*)\\)",
                Pattern.CASE_INSENSITIVE);
        String latest = null;
        MigrationVersion latestVersion = null;
        try (Stream<Path> files = Files.list(RESOURCES.resolve("db/migration"))) {
            for (Path file : files.toList()) {
                Matcher name = MIGRATION_FILE.matcher(file.getFileName().toString());
                if (!name.matches()) {
                    continue;
                }
                Matcher check = definition.matcher(Files.readString(file, StandardCharsets.UTF_8));
                String found = null;
                while (check.find()) {
                    found = check.group(1);
                }
                MigrationVersion version = MigrationVersion.fromVersion(name.group(1).replace('_', '.'));
                if (found != null && (latestVersion == null || version.compareTo(latestVersion) > 0)) {
                    latest = found;
                    latestVersion = version;
                }
            }
        }
        assertThat(latest).as(constraint + " のCHECK制約をmigrationから読めること").isNotNull();
        return quoted(latest, '\'');
    }

    /** Java source の {@code variable = "VALUE"} の値。 */
    private static Set<String> javaStringAssignments(String source, String variable) throws IOException {
        String code = Files.readString(MAIN_JAVA.resolve(source), StandardCharsets.UTF_8);
        Set<String> values = new TreeSet<>();
        Matcher matcher = Pattern.compile("\\b" + variable + "\\s*=\\s*\"([^\"]+)\"").matcher(code);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        assertThat(values).as(source + " の " + variable + " の代入値").isNotEmpty();
        return values;
    }

    /** JS の {@code (data.data && data.data.variable) || 'DEFAULT'} の既定値。 */
    private static String jsStringDefault(String file, String variable) throws IOException {
        String code = Files.readString(MODULES.resolve(file), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\\." + variable + "\\)\\s*\\|\\|\\s*'([^']+)'").matcher(code);
        assertThat(matcher.find()).as(file + " の " + variable + " の既定値").isTrue();
        return matcher.group(1);
    }

    /** JS の {@code const NAME = [ '...', ... ];} の要素。 */
    private static Set<String> jsArray(String file, String name) throws IOException {
        String code = Files.readString(MODULES.resolve(file), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("(?:const|let|var)\\s+" + name + "\\s*=\\s*\\[([^\\]]*)\\]").matcher(code);
        assertThat(matcher.find()).as(file + " の " + name).isTrue();
        return quoted(matcher.group(1), '\'');
    }

    /** Java source の {@code .method("VALUE")} の値。 */
    private static Set<String> javaCallArguments(String source, String method) throws IOException {
        String code = Files.readString(MAIN_JAVA.resolve(source), StandardCharsets.UTF_8);
        Set<String> values = new TreeSet<>();
        Matcher matcher = Pattern.compile("\\." + method + "\\(\"([^\"]+)\"\\)").matcher(code);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        assertThat(values).as(source + " の " + method + " の値").isNotEmpty();
        return values;
    }

    /** {@code SystemConfigServiceImpl} の SCHEMAS でキーに許す列挙値。 */
    private static Set<String> configEnumValues(String key) throws IOException {
        String code = Files.readString(MAIN_JAVA.resolve("com/ses/service/impl/SystemConfigServiceImpl.java"),
                StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("SCHEMAS\\.put\\(\"" + Pattern.quote(key)
                + "\", ConfigSchema\\.enumOf\\(([^)]*)\\)\\)").matcher(code);
        assertThat(matcher.find()).as("SCHEMAS の " + key).isTrue();
        return quoted(matcher.group(1), '"');
    }

    /**
     * JS の {@code const NAME = { KEY: ..., ... };} のキー。同じ名前の表が複数ある file では
     * {@code marker}（関数宣言など）より後ろの最初の表を読む。
     */
    private static Set<String> jsObjectKeys(String file, String marker, String name) throws IOException {
        String code = Files.readString(MODULES.resolve(file), StandardCharsets.UTF_8);
        int from = marker.isEmpty() ? 0 : code.indexOf(marker);
        assertThat(from).as(file + " の " + marker).isGreaterThanOrEqualTo(0);
        Matcher matcher = Pattern.compile("(?:const|let|var)\\s+" + name + "\\s*=\\s*\\{")
                .matcher(code.substring(from));
        assertThat(matcher.find()).as(file + " の " + name).isTrue();
        int open = from + matcher.end() - 1;
        String body = code.substring(open + 1, matchingParen(code, open));
        Set<String> keys = new TreeSet<>();
        Matcher key = Pattern.compile("(?m)^\\s*([A-Za-z_$][\\w$]*)\\s*:").matcher(body);
        while (key.find()) {
            keys.add(key.group(1));
        }
        assertThat(keys).as(file + " の " + name + " のキー").isNotEmpty();
        return keys;
    }

    /** JS の {@code var NAME = 'VALUE';} の値。 */
    private static Set<String> jsConstants(String file, String... names) throws IOException {
        String code = Files.readString(MODULES.resolve(file), StandardCharsets.UTF_8);
        Set<String> values = new TreeSet<>();
        for (String name : names) {
            Matcher matcher = Pattern.compile("(?:const|let|var)\\s+" + name + "\\s*=\\s*'([^']+)'").matcher(code);
            assertThat(matcher.find()).as(file + " の " + name).isTrue();
            values.add(matcher.group(1));
        }
        return values;
    }

    /** 保全hold画面の前提code（画面は最初の '.' を '_' へ置換して key にする）。 */
    private static Set<String> holdPrerequisiteCodes() throws ReflectiveOperationException, IOException {
        Set<String> codes = new TreeSet<>();
        for (String field : List.of("REASON_TARGET_TYPES", "REASON_MAX_SKEW")) {
            Field declared = PrivacyHoldDecisions.class.getDeclaredField(field);
            declared.setAccessible(true);
            codes.add(((String) declared.get(null)).replaceFirst("\\.", "_"));
        }
        // service が足す前提（code を足した時に、文言の無い key を画面に出さない。以前は subgateSignOffs の文言が無かった）
        Matcher added = Pattern.compile("missing[.]add[(]\"([^\"]+)\"[)]").matcher(Files.readString(
                Path.of("src/main/java/com/ses/privacy/production/retention/hold/PrivacyHoldService.java"),
                StandardCharsets.UTF_8));
        while (added.find()) {
            codes.add(added.group(1).replaceFirst("[.]", "_"));
        }
        assertThat(codes).contains("journal");
        return codes;
    }

    /** ライフサイクルの証跡種別の許可値（{@code LifecycleTemplateServiceImpl.EVIDENCE_TYPES}、package private）。 */
    @SuppressWarnings("unchecked")
    private static Set<String> lifecycleEvidenceTypes() throws ReflectiveOperationException {
        Field declared = Class.forName("com.ses.service.lifecycle.impl.LifecycleTemplateServiceImpl")
                .getDeclaredField("EVIDENCE_TYPES");
        declared.setAccessible(true);
        return new TreeSet<>((Set<String>) declared.get(null));
    }

    private static Set<String> enumNames(Enum<?>[] values) {
        Set<String> names = new TreeSet<>();
        Arrays.stream(values).forEach(value -> names.add(value.name()));
        return names;
    }

    private static Set<String> quoted(String text, char quote) {
        Set<String> values = new TreeSet<>();
        Matcher matcher = Pattern.compile(quote + "([^" + quote + "]+)" + quote).matcher(text);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private static Properties load(String bundle) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(RESOURCES.resolve(bundle), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
