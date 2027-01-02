package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.entity.SystemConfig;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.security.epoch.AuthorizationConfigKeys;
import com.ses.service.security.epoch.AuthorizationEpochAnchor;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * システム設定サービス実装。
 * 値はConcurrentHashMapにキャッシュし、put/初回アクセス時にDBと同期する。
 *
 * <p>NF01 F1（計画 §4.1）: 認可述語が読むキー（{@link AuthorizationConfigKeys}）の値を変える更新は
 * {@link #updateAll} だけが行い、全体epoch行を最初にX lockしてから旧値をlocking readで読み、値が変わった時だけ
 * 全体epochを同じtransactionで1進める。{@link #put} は台帳のキーを常に拒否する（他経路から認可キーを書いて増分を
 * 漏らさない。同じtransactionで全体epoch行をlock済みでも、putからは書かせない）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SystemConfigServiceImpl implements SystemConfigService {

    private final SystemConfigMapper systemConfigMapper;
    private final OutboundUrlGuard outboundUrlGuard;
    private final AuthorizationEpochFence authorizationEpochFence;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    private volatile boolean loaded = false;

    /** scope設定変更時のDashboardキャッシュ世代更新。テストスライスでは未配置でも動作させる。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.ScopeChangeInvalidator scopeChangeInvalidator;

    /** マスキング表示対象キー（Webhook URLは漏洩すると第三者が投稿可能になる機微情報のため） */
    private static final Set<String> MASKED_KEYS = Set.of("notification.webhook-url");

    /** マスキング済みであることを示すプレースホルダー値。保存時にこの値のまま送られてきた項目は更新しない。 */
    private static final String MASK_PLACEHOLDER = "********";

    /** Webhook URLの設定キー（保存時にSSRF観点で宛先を検証する対象） */
    private static final String KEY_WEBHOOK_URL = "notification.webhook-url";

    /** システム管理キー（画面からの直接編集・閲覧を禁止するキー。本番初回bootstrapの完了markerを含む） */
    private static final Set<String> SYSTEM_MANAGED_KEYS = Set.of("closing.confirmed-months",
            "attendance.sync.freee.cursor", "attendance.sync.last-result",
            "attendance.discrepancy.confirmed", com.ses.config.ProductionBootstrapCompletionLatch.CONFIG_KEY);

    /** 法人別cursor等、動的システム管理キーのprefix（R5-P2-03） */
    private static final String SYSTEM_MANAGED_PREFIX = "attendance.sync.freee.cursor.le.";

    /**
     * 月別の運用状態JSON（会計照合の無視リスト）。画面の一覧に出すと全行一括保存に混ざって
     * 未知キー400で他設定の保存まで道連れになるため、システム管理キーとして隠し・拒否する（#430）。
     */
    private static final String SYSTEM_MANAGED_IGNORE_PREFIX = "accounting.reconciliation.ignore.";

    private boolean isSystemManagedKey(String key) {
        return SYSTEM_MANAGED_KEYS.contains(key)
                // 削除した Integration Hub の outbound barrier の行（既存の DB に残っていても画面から変えさせない）
                || "integration.hub.outbound.runtime.v1".equals(key)
                // 削除した画面「機能の開放」の警告の日数（既存の DB に残っていても画面から変えさせない）
                || "feature-enablement.expiry-warning-days".equals(key)
                // #1025: クーリングは月単位へ移行し、旧・日数キーは読まない。
                // 既存行が一覧に混ざると全行一括保存が未知キーで落ちるため隠し・拒否する（#430）。
                || "compliance.cooling-period-days".equals(key)
                || key.startsWith(SYSTEM_MANAGED_PREFIX)
                || key.startsWith(SYSTEM_MANAGED_IGNORE_PREFIX);
    }

    private enum ConfigType { STRING, INT, DECIMAL, BOOLEAN, ENUM }

    private static class ConfigSchema {
        final ConfigType type;
        final java.util.Set<String> allowedValues;
        final BigDecimal min;
        final BigDecimal max;

        ConfigSchema(ConfigType type, java.util.Set<String> allowedValues, BigDecimal min, BigDecimal max) {
            this.type = type;
            this.allowedValues = allowedValues;
            this.min = min;
            this.max = max;
        }

        static ConfigSchema string() { return new ConfigSchema(ConfigType.STRING, null, null, null); }
        static ConfigSchema integer(Integer min, Integer max) { return new ConfigSchema(ConfigType.INT, null, min != null ? new BigDecimal(min) : null, max != null ? new BigDecimal(max) : null); }
        static ConfigSchema decimal(String min, String max) { return new ConfigSchema(ConfigType.DECIMAL, null, min != null ? new BigDecimal(min) : null, max != null ? new BigDecimal(max) : null); }
        static ConfigSchema bool() { return new ConfigSchema(ConfigType.BOOLEAN, java.util.Set.of("true", "false"), null, null); }
        static ConfigSchema enumOf(String... values) { return new ConfigSchema(ConfigType.ENUM, java.util.Set.of(values), null, null); }
    }

    private static final java.util.Map<String, ConfigSchema> SCHEMAS = new java.util.HashMap<>();
    static {
        SCHEMAS.put("company.name", ConfigSchema.string());
        SCHEMAS.put("company.representative", ConfigSchema.string());
        SCHEMAS.put("company.email", ConfigSchema.string());
        // #1172: 提案メールの {sender_phone} 用。未設定だと送信前に止まるため設定画面で入力できるようにする。
        SCHEMAS.put("company.phone", ConfigSchema.string());
        SCHEMAS.put("company.address", ConfigSchema.string());
        SCHEMAS.put("company.invoice-registration-number", ConfigSchema.string());
        SCHEMAS.put("company.bank-info", ConfigSchema.string());
        SCHEMAS.put(com.ses.common.util.FiscalYears.START_MONTH_KEY, ConfigSchema.integer(1, 12));
        // #230: ai_enabled / company_name / company_email / default_settlement_min/max は
        // どこからも読まれていない旧キー（V2 seedのみ）。一覧から隠し、書込みも未知キーとして拒否する。
        // DBの既存行は消さない（参照が無いため残っても動作に影響しない）。
        // 計算側は小数(0.10=10%)で乗算するため上限は1。commission.rate(百分数0–100)とは別の基準。
        SCHEMAS.put("billing.tax-rate", ConfigSchema.decimal("0", "1"));
        SCHEMAS.put("billing.payment-due-rule", ConfigSchema.enumOf("next-month-end", "next-next-month-end"));
        // #824: 消費税の端数処理（税率ごとに1回。V230 seed。既定DOWN=従来どおり切捨て）
        SCHEMAS.put("billing.tax-rounding-mode", ConfigSchema.enumOf("DOWN", "HALF_UP", "UP"));
        SCHEMAS.put("notice.contract-end-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("notice.proposal-stale-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("notice.bench-warn-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("scope.sales-own-data-only", ConfigSchema.bool());
        SCHEMAS.put("scope.sales-own-figures-only", ConfigSchema.bool());
        // マージン率等の情報提供（#1027）: 料金平均額の税込換算と未確定通知の期限。
        SCHEMAS.put("dispatch.margin.fee-tax-included", ConfigSchema.bool());
        SCHEMAS.put("dispatch.margin.fee-tax-rate-percent", ConfigSchema.decimal("0", "100"));
        SCHEMAS.put("dispatch.margin.deadline-months", ConfigSchema.integer(0, 12));
        SCHEMAS.put("commission.base-type", ConfigSchema.enumOf("粗利", "売上"));
        SCHEMAS.put("commission.rate", ConfigSchema.decimal("0", "100"));
        SCHEMAS.put("notification.webhook-url", ConfigSchema.string());
        SCHEMAS.put("notification.webhook-types", ConfigSchema.string());
        SCHEMAS.put("forecast.enabled", ConfigSchema.bool());
        SCHEMAS.put("forecast.assume-renew", ConfigSchema.bool());
        SCHEMAS.put("forecast.win-rate.screening", ConfigSchema.integer(0, 100));
        SCHEMAS.put("forecast.win-rate.first-interview", ConfigSchema.integer(0, 100));
        SCHEMAS.put("forecast.win-rate.second-interview", ConfigSchema.integer(0, 100));
        SCHEMAS.put("forecast.win-rate.awaiting", ConfigSchema.integer(0, 100));
        SCHEMAS.put("closing.confirmed-months", ConfigSchema.string()); // Actually JSON but string is fine
        SCHEMAS.put("cashflow.opening-balance", ConfigSchema.decimal(null, null));
        SCHEMAS.put("cashflow.fixed-cost", ConfigSchema.decimal(null, null));
        SCHEMAS.put("cashflow.alert-threshold", ConfigSchema.decimal(null, null));
        SCHEMAS.put("cashflow.bp-payment-site-months", ConfigSchema.integer(0, 12));
        SCHEMAS.put("cashflow.payroll-estimate", ConfigSchema.decimal(null, null));
        SCHEMAS.put("cashflow.payroll-employer-burden-rate", ConfigSchema.decimal("0", "100"));
        SCHEMAS.put("retention.risk.bench-warn-days", ConfigSchema.integer(0, 3650));
        SCHEMAS.put("retention.risk.followup-interval-days", ConfigSchema.integer(0, 3650));
        SCHEMAS.put("retention.risk.threshold", ConfigSchema.integer(0, 100));
        SCHEMAS.put("procurement.payment-max-days", ConfigSchema.integer(1, 60));
        // S11 T072: 外部勤怠同期（provider選択・tenant timezone・cursor・直近結果）
        // freee=月次サマリ送信・日次勤怠の照合取得（給与連携の接続と従業員対応付けを使う。FreeeAttendanceProvider参照）
        SCHEMAS.put("attendance.sync.provider", ConfigSchema.enumOf("mock", "freee"));
        SCHEMAS.put("attendance.sync.timezone", ConfigSchema.string());
        SCHEMAS.put("attendance.sync.freee.cursor", ConfigSchema.string()); // JSON/ISO cursor。操作状態
        SCHEMAS.put("attendance.sync.last-result", ConfigSchema.string()); // JSON。操作状態
        // S11 T073: 客先工数差異（閾値分・確認理由JSON。confirmedは操作状態）
        SCHEMAS.put("attendance.discrepancy.threshold-minutes", ConfigSchema.integer(0, 10080));
        SCHEMAS.put("attendance.discrepancy.confirmed", ConfigSchema.string()); // JSON。操作状態
        // S10 T064: 法定帳票のtemplate version（帳票種別別。既定1。帳票様式の更新時に管理者が変更する）
        SCHEMAS.put("compliance.template.EMPLOYMENT_CONDITIONS_STATEMENT.version", ConfigSchema.integer(1, 999));
        SCHEMAS.put("compliance.template.DISPATCH_NOTICE.version", ConfigSchema.integer(1, 999));
        SCHEMAS.put("compliance.template.DISPATCH_LEDGER.version", ConfigSchema.integer(1, 999));
        SCHEMAS.put("compliance.template.INDIVIDUAL_CONTRACT.version", ConfigSchema.integer(1, 999));
        // 待遇明示書2種（#1026。2026-10-01改正の説明を求められる旨を含む）
        SCHEMAS.put("compliance.template.HIRING_TREATMENT_STATEMENT.version", ConfigSchema.integer(1, 999));
        SCHEMAS.put("compliance.template.DISPATCH_TREATMENT_STATEMENT.version", ConfigSchema.integer(1, 999));
        // 労働条件通知書（#1258）。電子交付の本人希望の必須と社労士確認日は後で変えられる作りにする。
        SCHEMAS.put("compliance.template.LABOR_CONDITION_NOTICE.version", ConfigSchema.integer(1, 999));
        SCHEMAS.put("labor-notice.electronic.require-wish", ConfigSchema.bool());
        SCHEMAS.put("labor-notice.form.reviewed-date", ConfigSchema.string());
        SCHEMAS.put("labor-notice.form.version", ConfigSchema.string());
        // T066 M（外部専門家Review P2-2）: 派遣先通知書の猶予日数（派遣開始日から）。法定値gate確認待ちのconfig既定値
        SCHEMAS.put("compliance.delivery.notice-grace-days", ConfigSchema.integer(0, 365));
        // 健康管理（#1262/#1263）: 面接指導の期限と、50人未満のストレスチェック義務化日・再案内上限
        SCHEMAS.put("health.doctor-interview.implement-months", ConfigSchema.integer(0, 12));
        SCHEMAS.put("health.doctor-interview.opinion-months", ConfigSchema.integer(0, 12));
        SCHEMAS.put("health.stress-check.small-workplace-mandatory-from", ConfigSchema.string());
        SCHEMAS.put("health.stress-check.reminder-limit", ConfigSchema.integer(0, 10));
        // S13 T082/T086: ポータル利用規約versionと公開host（管理者が更新。V104でseed）
        SCHEMAS.put("portal.terms.current-version", ConfigSchema.integer(1, 9999));
        SCHEMAS.put("portal.base-domain", ConfigSchema.string());
        // S14 (engineer-self-service-portal-v2 / V105): サーベイ匿名閾値と経費の会計連携provider
        SCHEMAS.put("survey.min-answers", ConfigSchema.integer(1, 10000));
        // freee=承認後にfreeeへ自動送信（会計・支払連携のEXPENSE_DEAL_SYNCを使う）、manual=自動送信しない、
        // mock=開発用（freeeへは送らない。prodではsenderが無いため何もしない）、
        // ledger=自社帳簿へ計上（#1572 LedgerExpenseAccountingSender。#1574 段8の切り替え後は
        // この値へ変える。senderは実装済みだったがenumに無く、管理画面から選べなかった）。
        SCHEMAS.put("expense.accounting.provider", ConfigSchema.enumOf("freee", "manual", "mock", "ledger"));
        // #430: V53 seedのコンプライアンス閾値・ルール有効化キー。未登録だと一覧に表示されるのに
        // 全行一括保存が未知キー400になり、他設定の保存まで道連れで失敗していた。
        // ルール有効化キーは AbstractComplianceRule.enabledKey() の生成規則（codeを小文字化し
        // '_'→'-'）に対応する全11ルール分を登録する（SETTLEMENT_MISMATCHは旧キー actual-mismatch を維持）。
        SCHEMAS.put("compliance.max-tier", ConfigSchema.integer(0, 10));
        SCHEMAS.put("compliance.rule.tier-exceeded.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.direct-command.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.double-dispatch.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.actual-mismatch.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.missing-workplace-limitation-date.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.missing-command-person.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.missing-insurance-confirmation.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.missing-document-delivery.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.missing-instruction-route.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.risk-work-outside-period.enabled", ConfigSchema.bool());
        SCHEMAS.put("compliance.rule.deadline-document-delivery.enabled", ConfigSchema.bool());
        // 抵触日算定の上限月数・クーリング月数（#1025。既定は上限36か月・クーリング3か月）
        SCHEMAS.put("compliance.cooling-period-months", ConfigSchema.integer(0, 36));
        SCHEMAS.put("compliance.limitation.workplace-months", ConfigSchema.integer(1, 36));
        SCHEMAS.put("compliance.limitation.organization-months", ConfigSchema.integer(1, 36));
        // #430 横扫: seed済み（V50/V55/V56/V83/V98）またはコードから読まれるのに未登録だったキー。
        // 一覧（GET /api/system-configs）はDB行をそのまま返すため、1件でも未登録だと
        // 全行一括保存が未知キー400で全体失敗する。型・範囲は読取側の意味に合わせる。
        SCHEMAS.put("cashflow.alert-months", ConfigSchema.integer(0, 36));
        SCHEMAS.put("renewal.escalation-days", ConfigSchema.string()); // "30:営業,14:上長" 形式
        SCHEMAS.put("renewal.escalation-max-overdue-days", ConfigSchema.integer(null, 3650)); // 0以下で無期限
        SCHEMAS.put("skillsheet.templates", ConfigSchema.string()); // JSON形式
        SCHEMAS.put("leave.balance.source", ConfigSchema.enumOf("internal", "external"));
        SCHEMAS.put("leave.balance.types", ConfigSchema.string()); // カンマ区切りの休暇種別
        SCHEMAS.put("leave.sales-notification.types", ConfigSchema.string());
        SCHEMAS.put("overtime.limit.month-normal", ConfigSchema.integer(0, 2700)); // 法定45時間（分）
        SCHEMAS.put("overtime.limit.year-normal", ConfigSchema.integer(0, 21600)); // 法定360時間（分）
        SCHEMAS.put("overtime.limit.year-special", ConfigSchema.integer(0, 43200)); // 特別条項720時間（分）
        SCHEMAS.put("overtime.limit.month-total", ConfigSchema.integer(0, 6000)); // 月100時間未満（分）
        SCHEMAS.put("overtime.limit.multi-month-average", ConfigSchema.integer(0, 4800)); // 複数月平均80時間（分）
        SCHEMAS.put("overtime.limit.exceed-month-count", ConfigSchema.integer(0, 6)); // 年6回まで
        SCHEMAS.put("overtime.prorate-partial-month", ConfigSchema.bool());
        SCHEMAS.put("overtime.warning.threshold-percent", ConfigSchema.integer(0, 100));
        SCHEMAS.put("overtime.warning.recipients", ConfigSchema.string()); // カンマ区切り
        SCHEMAS.put("acceptance.accept-notify-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("acceptance.submission-target-month-offset", ConfigSchema.integer(-12, 12));
        SCHEMAS.put("attendance.submission-closing-day", ConfigSchema.integer(1, 31));
        SCHEMAS.put("order.ack-notify-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("order.receipt-notify-days", ConfigSchema.integer(0, 365));
        SCHEMAS.put("accounting.timezone", ConfigSchema.string());
        // #1434: V270 seedの面談リマインダー設定。未登録だと一覧に出るのに全行一括保存が
        // 未知キー400になり、他の設定まで保存できなかった（#430と同型）。
        // 前日通知の時刻は LocalTime として使うため0〜23時、直前通知は1週間（10080分）まで。
        SCHEMAS.put("interview.reminder-day-before-hour", ConfigSchema.integer(0, 23));
        SCHEMAS.put("interview.reminder-minutes-before", ConfigSchema.integer(0, 10080));
        // #1434の横扫: V265 seedのAI単価も未登録で同じく一括保存を止めていた。単価は0以上（0=未設定）。
        SCHEMAS.put("ai.price.input-yen-per-million-tokens", ConfigSchema.decimal("0", null));
        SCHEMAS.put("ai.price.output-yen-per-million-tokens", ConfigSchema.decimal("0", null));
        // #1709: 入金消込で手数料候補として提示する差額の上限（円。V310 seed、既定1000円）
        SCHEMAS.put("reconciliation.fee-limit-yen", ConfigSchema.integer(0, 1000000));
    }

    private void ensureLoaded() {
        if (!loaded) {
            synchronized (this) {
                if (!loaded) {
                    for (SystemConfig c : systemConfigMapper.selectList(null)) {
                        if (c.getConfigValue() != null) {
                            cache.put(c.getConfigKey(), c.getConfigValue());
                        }
                    }
                    loaded = true;
                }
            }
        }
    }

    @Override
    public String getString(String key, String defaultValue) {
        synchronized (this) {
            ensureLoaded();
            String v = cache.get(key);
            return StringUtils.hasText(v) ? v : defaultValue;
        }
    }

    @Override
    public int getInt(String key, int defaultValue) {
        String v = getString(key, null);
        if (v == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            log.warn("システム設定の数値変換に失敗しました: key={} value={}", key, v);
            return defaultValue;
        }
    }

    @Override
    public BigDecimal getDecimal(String key, BigDecimal defaultValue) {
        String v = getString(key, null);
        if (v == null) {
            return defaultValue;
        }
        try {
            return new BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            log.warn("システム設定の小数変換に失敗しました: key={} value={}", key, v);
            return defaultValue;
        }
    }

    @Override
    public void put(String key, String value, String description) {
        ConfigSchema schema = requireSchema(key);
        if (AuthorizationConfigKeys.contains(key)) {
            // 認可キーは updateAll（全体epoch行のX lock → 旧値のlocking read → 書込み → 増分）以外から書かせない
            // （計画 §4.1、§4.5）。全体epoch行をlock済みのtransactionでも put からは書かせない（W3-15 review P3-5）。
            throw new IllegalStateException("認可キーは updateAll でのみ更新できます: " + key);
        }
        write(key, value, description, schema, false);
    }

    /**
     * schema検証済みのキーを書く（{@link #put} と、全体epochのfenceを通した {@link #updateAll} の共通部分）。
     *
     * <p>{@code grandfatherUnchanged}（一括保存だけ）は、範囲を狭める前からDBに残っている
     * 範囲外の既存値を「変更せずそのまま再送」した行を救済する。免除するのは
     * 数値の範囲（range／min／max）違反だけで、型・選択肢・書式の違反は未変更でも
     * 免除しない（範囲を狭めた救済であって、不正値全般の追認ではない）。
     * 認可キー（{@link AuthorizationConfigKeys}）も免除対象から外す。認可述語が読む値の
     * 不正を一括保存で素通りさせないためで、範囲違反であっても400にする。
     * 値を変えた場合は従来どおり検証するので、範囲外のまま別の値へ書き換えることは
     * できない。既存値は残るため、管理者は範囲内の値へ直すか空欄にして保存し直すこと。</p>
     */
    private void write(String key, String value, String description, ConfigSchema schema,
                       boolean grandfatherUnchanged) {
        SystemConfig existing = systemConfigMapper.selectById(key);
        if (value != null && !value.isBlank()) {
            try {
                validateValue(key, value, schema);
            } catch (BusinessException e) {
                boolean unchangedExisting = grandfatherUnchanged && existing != null
                        && Objects.equals(existing.getConfigValue(), value)
                        && !AuthorizationConfigKeys.contains(key)
                        && isRangeViolation(e);
                if (!unchangedExisting) {
                    throw e;
                }
                log.warn("既存の範囲外設定値を未変更のため救済して保存します: key={}", key);
            }
        }

        // 自社の登録番号は T＋法人番号。検査用数字は値を変えた時だけ確かめる（既存値で一括保存を止めない）。
        if (value != null && !value.isBlank() && isInvoiceRegistrationNumberKey(key)
                && (existing == null || !Objects.equals(existing.getConfigValue(), value))
                && !com.ses.common.util.CorporateNumberUtils.isValid(value.trim().substring(1))) {
            throw BusinessException.of(400, "error.config.invalidValue.invoiceRegistrationNumberCheckDigit", key);
        }

        SystemConfig config = new SystemConfig(key, value, description);
        if (existing == null) {
            systemConfigMapper.insert(config);
        } else {
            systemConfigMapper.updateById(config);
        }
        // キャッシュ更新（トランザクションコミット後にのみ可視化する）。
        // put前はキャッシュを書き換えていないため、rollbackで旧値を書き戻さない。
        // 別トランザクションのcommit済み値をrollback callbackが上書きする競合を防ぐ。
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        // commit順序が逆転しても旧callbackが新値を上書きしないよう、
                        // 値は次回DBから再読込させる。scope generationもcommit側で別管理される。
                        // getString()と同じロック内で不可分に失効させ、空cache+loaded=trueの
                        // 窓からscope.sales-own-data-onlyがfalseへfail-openしないようにする。
                        synchronized (SystemConfigServiceImpl.this) {
                            cache.clear();
                            loaded = false;
                        }
                    }

                }
            );
        } else {
            if (value != null) {
                cache.put(key, value);
            } else {
                cache.remove(key);
            }
        }
    }

    private static boolean isInvoiceRegistrationNumberKey(String key) {
        return "company.invoice-registration-number".equals(key)
                || key.matches("legal_entity\\.\\d+\\.invoice-registration-number");
    }

    @Override
    public List<SystemConfig> all() {
        return systemConfigMapper.selectList(null);
    }

    /**
     * 画面からの一括更新。認可キーを含む場合は全体epoch行を最初にX lockし、旧値をlocking readで読む。
     *
     * <p>READ_COMMITTED にするのは、REPEATABLE READ で全体epoch行のlockより前に通常読取をしていると、旧値の読取が
     * lock前のsnapshotを返し得るため（W3-15 review P3-3）。外側transactionへ参加した場合は分離レベルが外側のままになるので、
     * 旧値・新値は分離レベルに依存しないlocking readで読む。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void updateAll(List<SystemConfig> configs) {
        // システム管理キーの拒否はDBに触れる前に行う（無効な要求で全体epoch行をlockしない）。
        Set<String> authorizationKeys = new TreeSet<>();
        if (configs != null) {
            for (SystemConfig c : configs) {
                if (isSystemManagedKey(c.getConfigKey())) {
                    throw BusinessException.of(400, "error.config.systemKey");
                }
                if (AuthorizationConfigKeys.contains(c.getConfigKey())) {
                    authorizationKeys.add(c.getConfigKey());
                }
            }
        }
        // NF01 F1（計画 §4.1）: payloadに認可キーがあれば、旧値を読む前に全体epoch行（lock rank 1）をX lockする。
        if (!authorizationKeys.isEmpty()) {
            authorizationEpochFence.lockForUpdate(AuthorizationEpochAnchor.global());
        }
        // #1688: expectedValue（画面を開いた時の値）が付いた行は、書く前に全行を
        // key順にlocking readして現在のDB値と比べる。1行でも違えば409で全体を断り、
        // 同じ送信の他の項目も保存しない。lockはcommitまで保持されるため、
        // 確認と書込みの間に別の保存が割り込んで古い値で上書きすることもない。
        // 認可キーは全体epoch行（lock rank 1）を先にlock済みで、その後にkey順で取る。
        // 認可キーの旧値もこのlocking readの結果を使う（cacheはafterCommitでしか失効しない）。
        Map<String, String> currentValues = verifyExpectedValues(configs);
        Map<String, String> beforeAuthorizationValues = new TreeMap<>();
        for (String key : authorizationKeys) {
            beforeAuthorizationValues.put(key, currentValues.get(key));
        }
        String previousScopeValue = authorizationKeys.contains(AuthorizationConfigKeys.SALES_OWN_DATA_ONLY)
                ? beforeAuthorizationValues.get(AuthorizationConfigKeys.SALES_OWN_DATA_ONLY)
                : null;
        String finalScopeValue = previousScopeValue;
        if (configs != null) {
            for (SystemConfig c : configs) {
                if (MASKED_KEYS.contains(c.getConfigKey()) && MASK_PLACEHOLDER.equals(c.getConfigValue())) {
                    // 画面上で変更されていない（マスキング表示のまま）ので既存値を維持する
                    continue;
                }
                // Webhook URLはSSRF観点で保存時にも検証する（送信時にも再検証するが、
                // 不正値の混入を早期に拒否する）。空文字は「未設定へ戻す」操作として許容する。
                if (KEY_WEBHOOK_URL.equals(c.getConfigKey()) && StringUtils.hasText(c.getConfigValue())) {
                    try {
                        outboundUrlGuard.validatePublicHttpsUrl(c.getConfigValue());
                    } catch (OutboundUrlException e) {
                        throw BusinessException.of(400, "error.config.webhookUrl");
                    }
                }
                if (AuthorizationConfigKeys.SALES_OWN_DATA_ONLY.equals(c.getConfigKey())) {
                    finalScopeValue = c.getConfigValue();
                }
                // 認可キーも含め、全体epoch行をlockしたこの経路だけが内部の書込みを直接呼ぶ（putは認可キーを拒否する）。
                try {
                    write(c.getConfigKey(), c.getConfigValue(), c.getDescription(),
                            requireSchema(c.getConfigKey()), true);
                } catch (org.springframework.dao.DuplicateKeyException e) {
                    // #1688: 行が無かったキーを同時に作った競合。古い画面からの保存として409で知らせる。
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
            }
        }
        if (!authorizationKeys.isEmpty()) {
            // 認可キーの値（書込み後のDB値）が変わった時だけ全体epochを1進める（同じ値の再保存・非認可キーでは進めない）。
            authorizationEpochFence.advanceIfChanged(AuthorizationEpochAnchor.global(),
                    beforeAuthorizationValues, readAuthorizationValues(authorizationKeys));
        }
        if (!Objects.equals(previousScopeValue, finalScopeValue) && scopeChangeInvalidator != null) {
            // ScopeChangeInvalidatorはトランザクションのafterCommitでのみ世代を進める。
            scopeChangeInvalidator.invalidate();
        }
    }

    /**
     * #1688: expectedValue付きの行について、現在のDB値（locking read）と画面を開いた時の値を比べる。
     * 伏せ字のまま送られてきた秘密の項目は書かないので比べない。伏せ字を新しい値へ変えた行は、
     * 画面が元の秘密の値を知らないため値では比べず、開いた時のfingerprint
     * （expectedValueFingerprint）と現在のDB値のfingerprintを比べる（PR #1702 review 低2）。
     * fingerprint未送信の旧画面・内部呼出しは従来どおり書く（expectedValueと同じ方針）。
     * 行が無いキーは、expectedValueが空（未設定として開いた）場合だけ通す。
     * DB値NULLと画面の空欄は同じ「未設定」として扱う。
     */
    private Map<String, String> verifyExpectedValues(List<SystemConfig> configs) {
        if (configs == null) {
            return Map.of();
        }
        Map<String, String> expectedByKey = new TreeMap<>();
        Map<String, String> expectedFingerprintByKey = new TreeMap<>();
        // expectedValueの無い行も含め、送信された全keyをkey順にlockしてから書く。
        // 書込み順（payload順）でlockを取ると、逆順の同時保存とdeadlockし得るため。
        Set<String> keysToLock = new TreeSet<>();
        for (SystemConfig c : configs) {
            if (c.getConfigKey() != null) {
                keysToLock.add(c.getConfigKey());
            }
            if (MASKED_KEYS.contains(c.getConfigKey())
                    && !MASK_PLACEHOLDER.equals(c.getConfigValue())
                    && c.isExpectedValueFingerprintProvided()) {
                // 伏せ字を新しい値（空へのクリアを含む）へ変える行だけが対象。
                expectedFingerprintByKey.put(c.getConfigKey(), c.getExpectedValueFingerprint());
            }
            if (!c.isExpectedValueProvided()) {
                continue;
            }
            if (MASKED_KEYS.contains(c.getConfigKey())
                    && (MASK_PLACEHOLDER.equals(c.getConfigValue())
                            || MASK_PLACEHOLDER.equals(c.getExpectedValue()))) {
                continue;
            }
            expectedByKey.put(c.getConfigKey(), c.getExpectedValue());
        }
        Map<String, String> currentByKey = new TreeMap<>();
        for (String key : keysToLock) {
            SystemConfig row = systemConfigMapper.selectByIdForUpdate(key);
            currentByKey.put(key, row == null ? null : row.getConfigValue());
        }
        for (Map.Entry<String, String> e : expectedByKey.entrySet()) {
            if (!Objects.equals(normalizeConfigValue(currentByKey.get(e.getKey())),
                    normalizeConfigValue(e.getValue()))) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        for (Map.Entry<String, String> e : expectedFingerprintByKey.entrySet()) {
            String currentFingerprint = com.ses.service.SystemConfigService.maskedValueFingerprint(
                    currentByKey.get(e.getKey()));
            String expectedFingerprint = e.getValue() == null ? "" : e.getValue();
            if (!java.security.MessageDigest.isEqual(
                    currentFingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    expectedFingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        return currentByKey;
    }

    private static String normalizeConfigValue(String value) {
        return value == null ? "" : value;
    }

    /**
     * 指定した認可キーの現在のDB値（行が無い・値がNULLのキーはNULLで持つ）。比較のため順序を固定する。
     * locking readのため、外側transactionのsnapshotに関係なく最新のcommit値（と自transactionの書込み）を読む。
     */
    private Map<String, String> readAuthorizationValues(Set<String> keys) {
        Map<String, String> values = new TreeMap<>();
        for (String key : keys) {
            SystemConfig row = systemConfigMapper.selectByIdForUpdate(key);
            values.put(key, row == null ? null : row.getConfigValue());
        }
        return values;
    }

    /** grandfather救済の対象になる範囲違反（range／min／max）か。型・選択肢・書式は対象外。 */
    private static boolean isRangeViolation(BusinessException e) {
        return switch (e.getMessageKey() == null ? "" : e.getMessageKey()) {
            case "error.config.invalidValue.range",
                 "error.config.invalidValue.min",
                 "error.config.invalidValue.max" -> true;
            default -> false;
        };
    }

    /**
     * 型・範囲の検証。#545: どの設定キーが不正で、何を入力すればよいかを項目別のメッセージで返す
     * （引数 {0} は設定キー。画面はこれで該当行を強調する）。
     */
    private static void validateValue(String key, String value, ConfigSchema schema) {
        if (schema.type == ConfigType.BOOLEAN || schema.type == ConfigType.ENUM) {
            if (schema.allowedValues != null && !schema.allowedValues.contains(value)) {
                throw BusinessException.of(400, "error.config.invalidValue.choice", key,
                        String.join(" / ", new TreeSet<>(schema.allowedValues)));
            }
        } else if (schema.type == ConfigType.INT || schema.type == ConfigType.DECIMAL) {
            BigDecimal num;
            try {
                num = new BigDecimal(value.trim());
            } catch (NumberFormatException e) {
                throw invalidNumber(key, schema);
            }
            if (schema.type == ConfigType.INT && num.scale() > 0 && num.stripTrailingZeros().scale() > 0) {
                throw invalidNumber(key, schema);
            }
            boolean belowMin = schema.min != null && num.compareTo(schema.min) < 0;
            boolean aboveMax = schema.max != null && num.compareTo(schema.max) > 0;
            if (belowMin || aboveMax) {
                if (schema.min != null && schema.max != null) {
                    throw BusinessException.of(400, "error.config.invalidValue.range", key,
                            schema.min.toPlainString(), schema.max.toPlainString());
                }
                if (belowMin) {
                    throw BusinessException.of(400, "error.config.invalidValue.min", key, schema.min.toPlainString());
                }
                throw BusinessException.of(400, "error.config.invalidValue.max", key, schema.max.toPlainString());
            }
        } else {
            validateStringFormat(key, value);
        }
    }

    @Override
    public java.util.Map<String, Object> inputRule(String key) {
        ConfigSchema schema = SCHEMAS.get(key);
        if (schema == null || schema.type == ConfigType.STRING) {
            return null;
        }
        java.util.Map<String, Object> rule = new java.util.LinkedHashMap<>();
        rule.put("type", schema.type.name());
        if (schema.min != null) rule.put("min", schema.min.toPlainString());
        if (schema.max != null) rule.put("max", schema.max.toPlainString());
        if (schema.allowedValues != null) rule.put("allowed", new TreeSet<>(schema.allowedValues));
        return rule;
    }

    private static BusinessException invalidNumber(String key, ConfigSchema schema) {
        return BusinessException.of(400, schema.type == ConfigType.INT
                ? "error.config.invalidValue.integer" : "error.config.invalidValue.number", key);
    }

    /** 休暇種別の正規値（LeaveServiceImpl.LEAVE_TYPES と同じ）。一覧に無い値を入れると対象が0件になる（#1063）。 */
    private static final java.util.Set<String> LEAVE_TYPE_VALUES =
            java.util.Set.of("有給", "半休", "時間休", "代休", "欠勤", "特別休暇");

    /** カンマ区切りの一覧が許容値だけから成るか確かめる（空要素・重複も不正）。 */
    private static void validateCsvSubset(String key, String value, java.util.Set<String> allowed) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String part : value.split(",", -1)) {
            String trimmed = part.trim();
            if (!allowed.contains(trimmed) || !seen.add(trimmed)) {
                throw BusinessException.of(400, "error.config.invalidValue.choice", key,
                        String.join(" / ", new java.util.TreeSet<>(allowed)));
            }
        }
    }

    private static void validateStringFormat(String key, String value) {
        if ("leave.balance.types".equals(key) || "leave.sales-notification.types".equals(key)) {
            validateCsvSubset(key, value, LEAVE_TYPE_VALUES);
        } else if ("overtime.warning.recipients".equals(key)) {
            validateCsvSubset(key, value, java.util.Set.of("self", "manager", "hr"));
        } else if ("notification.webhook-types".equals(key)) {
            // 通知種別に正規の一覧クラスが無いため、種別コードの形（大文字・数字・_）だけを確かめる。
            // 小文字の打ち間違い（zzz等）で転送対象が0件になるのを防ぐ（#1063）。
            for (String part : value.split(",", -1)) {
                if (!part.trim().matches("[A-Z][A-Z0-9_]*")) {
                    throw BusinessException.of(400, "error.config.invalidValue.webhookTypes", key);
                }
            }
        } else if (isInvoiceRegistrationNumberKey(key)) {
            // 適格請求書発行事業者の登録番号は T + 13桁（空欄は未設定として write 側で許容済み）。
            if (!value.trim().matches("T[0-9]{13}")) {
                throw BusinessException.of(400, "error.config.invalidValue.invoiceRegistrationNumber", key);
            }
        } else if ("renewal.escalation-days".equals(key)) {
            String[] parts = value.split(",");
            boolean hasStage = false;
            for (String part : parts) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) {
                    throw BusinessException.of(400, "error.config.invalidValue.escalationDays", key);
                }
                String[] kv = trimmed.split(":", 2);
                if (kv.length != 2 || !Set.of("営業", "上長").contains(kv[1].trim())) {
                    throw BusinessException.of(400, "error.config.invalidValue.escalationDays", key);
                }
                try {
                    int days = Integer.parseInt(kv[0].trim());
                    if (days < 0) {
                        throw BusinessException.of(400, "error.config.invalidValue.escalationDays", key);
                    }
                } catch (NumberFormatException e) {
                    throw BusinessException.of(400, "error.config.invalidValue.escalationDays", key);
                }
                hasStage = true;
            }
            if (!hasStage) {
                throw BusinessException.of(400, "error.config.invalidValue.escalationDays", key);
            }
        } else if ("accounting.timezone".equals(key) || key.startsWith("accounting.timezone.")) {
            try {
                java.time.ZoneId.of(value.trim());
            } catch (java.time.DateTimeException e) {
                throw BusinessException.of(400, "error.config.invalidValue.timezone", key);
            }
        } else if ("skillsheet.templates".equals(key)) {
            try {
                com.fasterxml.jackson.databind.JsonNode node =
                        new com.fasterxml.jackson.databind.ObjectMapper().readTree(value);
                if (node == null || !node.isArray()) {
                    throw BusinessException.of(400, "error.config.invalidValue.jsonArray", key);
                }
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                throw BusinessException.of(400, "error.config.invalidValue.jsonArray", key);
            }
        }
    }

    private static ConfigSchema requireSchema(String key) {
        ConfigSchema schema = SCHEMAS.get(key);
        if (schema != null) {
            return schema;
        }
        // 動的キー（法人別・テナント別）。行が存在すると一覧に表示されるため、未対応だと
        // 全行一括保存が未知キー400で全体失敗する（#430）。許可する形は読取側の生成規則に限定する。
        if (key != null && (key.matches("legal_entity\\.\\d+\\.(address|invoice-registration-number)")
                || key.matches("accounting\\.timezone\\..+"))) {
            return ConfigSchema.string();
        }
        throw BusinessException.of(400, "error.config.unknownKey");
    }
}
