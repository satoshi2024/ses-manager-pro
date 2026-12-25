package com.ses.service.labor;

/**
 * 自動作成した復帰版の下書きであることを示す、内部向けの注記。
 *
 * <p>下書きの備考に入れて画面の表示（復帰版バッジ）で分かるようにするが、
 * 本人へ渡す労働条件通知書には出してはいけない。そのため確定の時に
 * 備考から取り除き、通知書の生成でも取り除く（確定済みの版に残っている
 * 場合の二重の保険）。</p>
 */
public final class RevertDraftNote {

    /** 自動作成した復帰版の下書きであることの印。 */
    public static final String MARKER = "【自動作成】";

    /** 備考へ入れる注記の全文。 */
    public static final String TEXT = MARKER
            + "期間限定の変更版の確定で後続期間が空くため、元の条件に戻す復帰版の下書きを"
            + "自動作成しました。内容を確認して確定してください。";

    private RevertDraftNote() {
    }

    /** 備考の末尾へ注記を付ける（既に付いていれば付け直して1つだけにする）。 */
    public static String appendTo(String remarks) {
        String base = strip(remarks);
        return base == null || base.isBlank() ? TEXT : base + "\n" + TEXT;
    }

    /**
     * 備考から注記を取り除く。注記が無ければそのまま返し、
     * 注記だけだった場合は {@code null} を返す。
     */
    public static String strip(String remarks) {
        if (remarks == null || !remarks.contains(TEXT)) {
            return remarks;
        }
        String stripped = remarks.replace(TEXT, "")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
        return stripped.isBlank() ? null : stripped;
    }
}
