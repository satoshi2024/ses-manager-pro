package com.ses.common.audit;

import java.util.List;

/**
 * 健康情報に関わる監査ログの行の分類（#1401）。
 *
 * <p>健康情報は指名された担当者だけが見られる。監査ログの画面・CSVは管理者向けだが、
 * 未指名の管理者に「誰が・いつ面接指導を申し出たか」が見えてはならないため、
 * 健康の行は担当の action を持つ人にだけ見せる。記録自体は残す。
 * 分類は URI・application code・対象種別のどれかで判定し、どれか1つでも
 * 見られない分類に当たればその行は出さない（fail-closed）。</p>
 */
public final class HealthAuditRows {

    private HealthAuditRows() {
    }

    /**
     * 健康の分類と、その行を見られる action。
     *
     * <p>画面の URI は {@code /health}（対象者）の下に健診・面接指導・
     * ストレスチェックの画面がぶら下がるため、{@code /health} を接頭辞で
     * 当てると担当外の画面の行まで対象者担当の行になってしまう。
     * そのため対象者画面は完全一致（{@code exactUris}）で判定し、
     * 配下の画面はそれぞれの分類の接頭辞で判定する。</p>
     */
    public enum Category {
        WORKER("health-worker.view",
                List.of("/api/health-workers"),
                List.of("/health"),
                List.of("HEALTH_WORKER", "HEALTH_WORKPLACE", "HEALTH_POLICY", "HEALTH_RETENTION"),
                List.of("HEALTH_WORKER", "HEALTH_POLICY", "HEALTH_RETENTION", "LABOR_WORKPLACE", "ACCESS_LOG"),
                List.of()),
        CHECKUP("health-check.view",
                List.of("/api/health-checks", "/api/profile/health/checkups", "/health/checkups"),
                List.of(),
                List.of("HEALTH_CHECKUP", "HEALTH_RESTRICTION"),
                List.of("HEALTH_CHECKUP", "CHECKUP"),
                List.of()),
        INTERVIEW("doctor-interview.view",
                List.of("/api/doctor-interviews", "/api/profile/health/interviews", "/health/doctor-interviews"),
                List.of(),
                List.of("HEALTH_INTERVIEW"),
                List.of("DOCTOR_INTERVIEW"),
                List.of()),
        STRESS("stress-check.view",
                List.of("/api/stress-checks", "/health/stress-checks"),
                List.of(),
                List.of("HEALTH_STRESS"),
                List.of(),
                List.of("STRESS_CHECK"));

        private final String viewAction;
        private final List<String> uriPrefixes;
        private final List<String> exactUris;
        private final List<String> codePrefixes;
        private final List<String> referenceTypes;
        private final List<String> referencePrefixes;

        Category(String viewAction, List<String> uriPrefixes, List<String> exactUris,
                 List<String> codePrefixes,
                 List<String> referenceTypes, List<String> referencePrefixes) {
            this.viewAction = viewAction;
            this.uriPrefixes = uriPrefixes;
            this.exactUris = exactUris;
            this.codePrefixes = codePrefixes;
            this.referenceTypes = referenceTypes;
            this.referencePrefixes = referencePrefixes;
        }

        public String viewAction() {
            return viewAction;
        }

        public List<String> uriPrefixes() {
            return uriPrefixes;
        }

        /** 接頭辞ではなく完全一致で当てる URI（配下に別分類の画面があるもの）。 */
        public List<String> exactUris() {
            return exactUris;
        }

        public List<String> codePrefixes() {
            return codePrefixes;
        }

        public List<String> referenceTypes() {
            return referenceTypes;
        }

        public List<String> referencePrefixes() {
            return referencePrefixes;
        }
    }

    /** 分類を特定できない健康の URI（健康サービスの監査行など）。 */
    public static final List<String> GENERIC_URIS =
            List.of("/api/health", "/api/profile/health", "/profile/health");

    /**
     * 分類を特定できない健康の URI の接頭辞。既知の分類に当たらない
     * 健康配下の行（未知の画面・入口）は、分類が分からないものとして
     * fail-closed で隠すために使う。
     */
    public static final List<String> GENERIC_URI_PREFIXES =
            List.of("/health/", "/api/health/", "/api/profile/health/", "/profile/health/");

    /** 既知の健康 application code の接頭辞（全部）。 */
    public static List<String> knownCodePrefixes() {
        return java.util.Arrays.stream(Category.values())
                .flatMap(c -> c.codePrefixes().stream())
                .toList();
    }

    /** URI が健康情報の入口か（application log に利用者名と一緒に残さないため）。 */
    public static boolean isHealthUri(String uri) {
        if (uri == null) {
            return false;
        }
        if (GENERIC_URIS.contains(uri)) {
            return true;
        }
        for (String prefix : GENERIC_URI_PREFIXES) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        for (Category category : Category.values()) {
            if (category.exactUris().contains(uri)) {
                return true;
            }
            for (String prefix : category.uriPrefixes()) {
                if (uri.equals(prefix) || uri.startsWith(prefix + "/")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 監査の行が健康情報に関わるか（log への転記を伏せるため）。 */
    public static boolean isHealthRow(String uri, String applicationCode) {
        return isHealthUri(uri)
                || (applicationCode != null && applicationCode.startsWith("HEALTH_"));
    }
}
