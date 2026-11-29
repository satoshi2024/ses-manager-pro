package com.ses.config.feature;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 段階公開する機能（S-NF）と、その機能スイッチがOFFの時に遮断する入口の一覧。
 *
 * <p>ここは「権限」ではなく「公開可否」の台帳である。OFFの機能は管理者を含む全利用者・
 * 未認証利用者に対して404になり、サイドバーからも消える（認証済み利用者には存在しないURLと
 * 同じ404。未認証利用者は通常URLだとlogin誘導/401になるため、その差は残る）。
 * 入口を追加した場合は必ずここへ登録すること（{@code FeatureSwitchRouteCoverageTest} が
 * NF配下のcontroller・scheduler・sidebar項目の登録漏れと、NF外の入口の誤遮断を検出する）。
 *
 * <p>照合はURIのパス区切り単位で行う（{@code /lifecycle} は {@code /lifecycle/1} に一致し、
 * {@code /lifecycle-x} には一致しない）。完全一致パスは静的ファイル等の単体URL用で、
 * 大文字小文字と末尾の {@code /} を区別しない（Windows開発機のfile system classpath対策）。
 *
 * <p>子スイッチ: 親機能の一部だけを段階公開する場合は、親を第1引数に取る子機能として登録する
 * （例: {@link #NF02_CUSTOMER_PORTAL}）。子の実効値は「親がON かつ 子がON」であり、親がOFFなら
 * 子の設定値に関係なくOFFになる（{@link FeatureSwitches#isEnabled}）。子が持つ入口は親の遮断表から
 * 外して子へ移す（同じpathを親子の両方に登録しない）。入口を持たない子（例: {@link #NF03_CERTIFICATION_PII}）は
 * 画面の入力欄の表示制御とservice層の入力拒否だけに使う。設定キーは {@code app.features.<key>.enabled}
 * （{@code key} は小文字・{@code _} を {@code -} に置換した名前）、環境変数は {@code FEATURE_<NAME>_ENABLED}。
 */
public enum Feature {

    /** NF-01 ライフサイクル管理・退社ゲート。 */
    NF01("ライフサイクル管理・退社ゲート",
            List.of("/lifecycle", "/my/lifecycle"),
            List.of("/api/lifecycle", "/api/my/lifecycle"),
            List.of(),
            List.of("lifecycle", "myLifecycle")),

    /**
     * NF-01の子: 二者確認（DUAL_CONFIRMATION）の提出・確認・差戻し（NF01細粒度epoch計画 §5.11、W3-21a）。
     *
     * <p>遮断するURLは持たない（{@link #NF03_CERTIFICATION_PII} と同じ形）。二者確認のAPI
     * （{@code /api/lifecycle/tasks/{id}/dual-confirmation/**}、{@code /api/my/lifecycle/tasks/{id}/dual-confirmation/**}）は
     * 親のNF-01の遮断表に属し、本スイッチがOFFの間はservice層（{@code LifecycleDualConfirmationCoordinator}）が
     * 400 {@code error.lifecycle.dualConfirmationDisabled} で拒否する。業務commentを書き込む経路であるため、
     * Privacyの署名（計画 §10・§12 O-8）が確認されていなければ開けない（機能の開放の条件
     * {@code LifecycleDualConfirmationEnablementConditions}。起動は止めず、この開放単位だけを閉じる。FE-B01）。</p>
     */
    NF01_DUAL_CONFIRMATION(NF01, "二者確認（DUAL_CONFIRMATION）の提出・確認",
            List.of(),
            List.of(),
            List.of(),
            List.of()),

    /**
     * NF-02 カスタマーサクセス・サービスデスク（内部画面）。
     * 顧客ポータルの問い合わせは子スイッチ {@link #NF02_CUSTOMER_PORTAL} で別に公開する。
     */
    NF02("カスタマーサクセス・サービスデスク",
            List.of("/service-desk", "/customer-success"),
            List.of("/api/service-desk", "/api/customer-success"),
            List.of(),
            List.of("service-desk", "customer-success")),

    /**
     * NF-02の子: 顧客ポータルの問い合わせ（起票・返信・CSAT・添付）。
     *
     * <p>既定はOFF。初回リリースでは NF-02 本体とともに開く（2026-11-22 利用者決定で B-NF02-2 の「第二段階」を変更。
     * feature-switches.md 3.1・3.4。prod は環境変数ではなく画面「機能の開放」で開く）。NF-02がONでも本スイッチがOFFなら
     * portalの問い合わせAPIは404、portal画面の「問い合わせ」タブ・モーダル・scriptは出さない。
     */
    NF02_CUSTOMER_PORTAL(NF02, "顧客ポータルの問い合わせ（起票・返信・CSAT）",
            List.of(),
            List.of("/api/portal/customer/service-desk"),
            List.of(),
            List.of()),

    /** NF-03 資格・学習・スキルギャップ。 */
    NF03("資格・学習・スキルギャップ",
            List.of("/certification-learning-skill-gap", "/my/certification-learning-skill-gap"),
            List.of("/api/certification-learning-gap", "/api/my/certification-learning-gap"),
            List.of(),
            List.of("certification-learning-skill-gap", "myCertificationLearningGap")),

    /**
     * NF-03の子: 資格番号（retention class {@code CERTIFICATION_PII}）の入力。
     *
     * <p>遮断するURLは持たない。OFFの間は資格申請・再申請で資格番号を受け付けず（service層で拒否）、
     * 本人画面の資格番号入力欄を出さない。既定はOFFで、初回リリースでは DG-07（保持年数・破棄）の承認を前提に開く
     * （2026-11-22 利用者決定で B-NF03-1 の「DG-07 承認まで本番はOFF」を変更。feature-switches.md 3.4。prod は環境変数では
     * なく画面「機能の開放」で、DG-07 の署名の確認の後に開く）。
     * 資格の取得日・期限・証憑、学習計画、skill gap等の非PII部分はNF-03本体のスイッチに従う。
     */
    NF03_CERTIFICATION_PII(NF03, "資格番号（CERTIFICATION_PII）の入力",
            List.of(),
            List.of(),
            List.of(),
            List.of()),

    /**
     * NF-04 要員PWAシェル（Service Worker登録・インストール用manifest）。
     *
     * <p>次は既存セルフサービス画面の日次入力queueそのもの（またはその復旧経路）なので、このスイッチの
     * 対象外とする。遮断すると日次入力が止まる、または未同期の下書きを復旧できずlogout時に失われる。
     * <ul>
     *   <li>{@code /api/my/pwa/{attendance,timesheet,expenses,change-requests}}、{@code /api/my/session-context}、
     *       {@code /js/pwa-queue.js}（通常の保存経路とuser scope bootstrap）</li>
     *   <li>{@code /offline.html} と {@code /api/my/pwa/restore/**}（ロック済み下書きの復元。パスワード再認証が必須）</li>
     * </ul>
     */
    NF04("要員PWAシェル（Service Worker・manifest）",
            List.of(),
            List.of(),
            List.of("/service-worker.js", "/manifest.webmanifest"),
            List.of()),

    /**
     * NF-05 公開API の inbound（read API・inbound webhook）。機能の開放の開放単位（feature-enablement-console design §3.4）。
     *
     * <p>prefix・menu を持たない（{@link FeatureSwitchFilter} は何も遮断しない）。inbound の 404 は既存の
     * {@code ExternalApiDisabledFilter} が行う。開ける変更は次の起動で反映し、閉じる変更は即時に反映する（D-2。段階 D）。
     * 設定値は {@code integration.hub.public-api.enabled}（{@link FeatureSwitchProperties#toggle} が返す）。
     */
    NF05_INBOUND("公開APIのinbound（read API・inbound webhook）",
            List.of(),
            List.of(),
            List.of(),
            List.of()),

    /**
     * NF-05 公開API の outbound（outbound webhook の送信）。prefix・menu を持たない。設定値は
     * {@code integration.hub.external-transport.enabled}。inbound と親子にしない（独立に開く）。
     */
    NF05_OUTBOUND("公開APIのoutbound（outbound webhookの送信）",
            List.of(),
            List.of(),
            List.of(),
            List.of()),

    /**
     * NF-06 データ移行・取込センター（初回はupload・検証・preview・error export・source/mapping管理だけ）。
     *
     * <p>入口は取込センター画面 {@code /import-center}（W3-12）とAPI {@code /api/import-center}、menu key は
     * {@code import-center}（V193）。apply系はこのスイッチではなく、route不在・{@code ActionPermissionResolver} の
     * null解決・admission portで閉じる（B-NF06-3）。
     */
    NF06("データ移行・取込センター",
            List.of("/import-center"),
            List.of("/api/import-center"),
            List.of(),
            List.of("import-center")),

    /**
     * NF-07 保持・保全（policy説明・catalog・hold）。production-bridge-phased-plan.md §3.1.2。
     *
     * <p>設定キーは {@code app.features.*} ではなく {@code privacy.retention.enabled}（環境変数
     * {@code PRIVACY_RETENTION_ENABLED}）。値の正本は {@code PrivacyFeatureProperties} で、{@code app.features.*} 側に
     * 別名は作らない。prefixは入口のcontrollerを追加するbatchで足す（W3-14 が {@code /api/privacy/policies}、
     * F2 が {@code /api/privacy/catalog}、A1H が {@code /api/privacy/holds}・{@code /privacy/holds}）。
     * {@code /privacy} 自体は前方一致にも完全一致にも登録しない。登録済みの入口は OFF の間、{@code FeatureSwitchFilter} と service 層の
     * {@code PrivacyAccessGuard} が同じ本文の404にする。登録していない {@code /api/privacy/<x>} には handler が無く
     * guard も通らないため、privacy-admin 以外の管理者は {@code MenuPermissionFilter} の403、privacy-admin は Spring の404になる
     * （入口を足す batch は必ずここへ prefix を登録し、guard を通す）。
     * DSAR（{@code privacy.dsar.enabled}）は親子にしない別の最上位機能 {@link #NF07_DSAR} である（A2a、C-1）。
     */
    NF07_RETENTION("プライバシー保持・保全（policy説明・catalog・hold）",
            List.of("/privacy/holds"),
            List.of("/api/privacy/policies", "/api/privacy/catalog", "/api/privacy/holds"),
            List.of(),
            List.of("privacy-retention")),

    /**
     * NF-07 本人請求（DSAR）。production-bridge-phased-plan.md §3.1.2・§3.5（A2a で受付〜SCOPED、A2b で検索〜交付記録）。
     *
     * <p>{@link #NF07_RETENTION} とは親子にしない（片方だけを公開できる）。設定キーは {@code privacy.dsar.enabled}
     * （環境変数 {@code PRIVACY_DSAR_ENABLED}）で、値の正本は {@code PrivacyFeatureProperties}。{@code app.features.*} に
     * 別名は作らない。入口は A2a の {@code /privacy/dsar}・{@code /api/privacy/dsar}。A2b の承認・package の入口もこの配下に
     * 置くため、OFF の間は {@code FeatureSwitchFilter} と service 層の {@code PrivacyAccessGuard} が同じ本文の404にし、
     * 期限の通知（{@code PrivacyDsarDeadlineScheduler}）も止まる。</p>
     */
    NF07_DSAR("プライバシー本人請求（DSAR）",
            List.of("/privacy/dsar"),
            List.of("/api/privacy/dsar"),
            List.of(),
            List.of("privacy-dsar")),

    /** NF-10 定期管理レポート。 */
    NF10("定期管理レポート",
            List.of("/management-reports"),
            List.of("/api/management-reports"),
            List.of(),
            List.of("management-report"));

    /** 親機能。最上位の機能はnull。 */
    private final Feature parent;
    private final String displayName;
    private final List<String> pagePrefixes;
    private final List<String> apiPrefixes;
    private final List<String> exactPaths;
    private final List<String> menuKeys;

    Feature(String displayName, List<String> pagePrefixes, List<String> apiPrefixes,
            List<String> exactPaths, List<String> menuKeys) {
        this(null, displayName, pagePrefixes, apiPrefixes, exactPaths, menuKeys);
    }

    Feature(Feature parent, String displayName, List<String> pagePrefixes, List<String> apiPrefixes,
            List<String> exactPaths, List<String> menuKeys) {
        this.parent = parent;
        this.displayName = displayName;
        this.pagePrefixes = pagePrefixes;
        this.apiPrefixes = apiPrefixes;
        this.exactPaths = exactPaths;
        this.menuKeys = menuKeys;
    }

    /**
     * 設定キー・テンプレートで使う小文字の識別子（例: {@code nf01}、子スイッチは {@code nf02-customer-portal}）。
     */
    public String key() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** 親機能（最上位の機能は空）。 */
    public Optional<Feature> parent() {
        return Optional.ofNullable(parent);
    }

    /** 最上位の機能（自身が最上位なら自身）。入口の所属NFはこの値で判定する。 */
    public Feature root() {
        Feature current = this;
        while (current.parent != null) {
            current = current.parent;
        }
        return current;
    }

    /** 最上位の機能か。 */
    public boolean isTopLevel() {
        return parent == null;
    }

    /** 最上位の機能の一覧（宣言順）。 */
    public static List<Feature> topLevel() {
        return Arrays.stream(values()).filter(Feature::isTopLevel).toList();
    }

    /**
     * 設定プロパティ名（例: {@code app.features.nf01.enabled}。NF-07は {@code privacy.retention.enabled} と
     * {@code privacy.dsar.enabled}）。
     */
    public String propertyName() {
        if (this == NF05_INBOUND) {
            return "integration.hub.public-api.enabled";
        }
        if (this == NF05_OUTBOUND) {
            return "integration.hub.external-transport.enabled";
        }
        if (this == NF07_RETENTION) {
            return "privacy.retention.enabled";
        }
        if (this == NF07_DSAR) {
            return "privacy.dsar.enabled";
        }
        return "app.features." + key() + ".enabled";
    }

    /**
     * 運用で上書きする環境変数名（例: {@code FEATURE_NF01_ENABLED}。NF-07は {@code PRIVACY_RETENTION_ENABLED} と
     * {@code PRIVACY_DSAR_ENABLED}）。
     */
    public String environmentVariable() {
        if (this == NF05_INBOUND) {
            return "INTEGRATION_HUB_PUBLIC_API_ENABLED";
        }
        if (this == NF05_OUTBOUND) {
            return "INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED";
        }
        if (this == NF07_RETENTION) {
            return "PRIVACY_RETENTION_ENABLED";
        }
        if (this == NF07_DSAR) {
            return "PRIVACY_DSAR_ENABLED";
        }
        return "FEATURE_" + name() + "_ENABLED";
    }

    public String displayName() {
        return displayName;
    }

    public List<String> pagePrefixes() {
        return pagePrefixes;
    }

    public List<String> apiPrefixes() {
        return apiPrefixes;
    }

    public List<String> exactPaths() {
        return exactPaths;
    }

    public List<String> menuKeys() {
        return menuKeys;
    }

    /** このpathがこの機能の入口に該当するか（context path除去済みのpathを渡す）。 */
    public boolean matches(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        if (matchesExactPath(path)) {
            return true;
        }
        return pagePrefixes.stream().anyMatch(prefix -> matchesSegmentPrefix(path, prefix))
                || apiPrefixes.stream().anyMatch(prefix -> matchesSegmentPrefix(path, prefix));
    }

    /** 静的ファイルの完全一致。大文字小文字と末尾の {@code /} の表記ゆれも同じファイルとみなす。 */
    private boolean matchesExactPath(String path) {
        String candidate = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return exactPaths.stream().anyMatch(exact -> exact.equalsIgnoreCase(candidate));
    }

    /** pathが該当する機能。どの機能の入口でもなければ空。 */
    public static Optional<Feature> forPath(String path) {
        return Arrays.stream(values()).filter(feature -> feature.matches(path)).findFirst();
    }

    /** パス区切り単位の前方一致。{@code prefix} 自身と {@code prefix + "/..."} だけを一致とみなす。 */
    static boolean matchesSegmentPrefix(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
