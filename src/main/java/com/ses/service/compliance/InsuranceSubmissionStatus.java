package com.ses.service.compliance;

/**
 * 保険3種（健康保険・厚生年金・雇用保険）の届出状態の値（#1021）。
 *
 * <p>契約compliance profile の {@code health_insurance_status} 等と、
 * worker snapshot の同名列にはこの2値だけを入れる。加入義務が無い場合は
 * {@link #NOT_SUBMITTED} とし、理由（{@code *_missing_reason}）にその旨を書く。
 * 空（NULL）は未入力で、提出済みとも未提出とも決めない。</p>
 *
 * <p>選択式へ変える前の自由入力値（例:「加入済み」）はこの2値のどちらでもない。
 * 画面では「要確認」として原文を表示し、次回保存で選び直させる。
 * 帳票側でも、2値以外はそのまま印字せず未確認として扱うこと。</p>
 */
public final class InsuranceSubmissionStatus {

    /** 提出済み。 */
    public static final String SUBMITTED = "SUBMITTED";

    /** 未提出。理由と提出予定日が必須。 */
    public static final String NOT_SUBMITTED = "NOT_SUBMITTED";

    private InsuranceSubmissionStatus() {
    }

    /** 選択肢にある値か。自由入力の既存値はfalseになる。 */
    public static boolean isKnown(String status) {
        return SUBMITTED.equals(status) || NOT_SUBMITTED.equals(status);
    }

    /**
     * 帳票の印字値。未入力は null のまま返し、2値以外（以前の自由入力）は原文を出さず「未確認」とする。
     */
    public static String printLabel(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        return switch (status) {
            case SUBMITTED -> "提出済み";
            case NOT_SUBMITTED -> "未提出";
            default -> "未確認";
        };
    }
}
