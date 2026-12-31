package com.ses.dto.invoice;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 返還請求書の発行（#824・#858-10/11）。件名・備考は省略可（省略時は原請求書から引き継ぐ）。
 *
 * <p>{@code lines} を省略すると残額全額の返還（従来の全額反転。既に一部返還済みなら残り全額）。
 * {@code lines} を指定すると明細単位・金額指定の部分返還になる。
 * {@code amount} は税抜金額で、原明細と同じ符号方向で指定する
 * （控除行のような負の明細は負の金額で指定し、返還明細は正になる）。
 * 累計返還が原明細を超える指定は拒否する。基本行＋超過／控除行のような
 * 同一実績の内訳は、明細ごとではなく実績単位の純額（控除後の請求額）も
 * 上限とし、控除行を残したまま基本行だけを純額超まで返還することはできない（#1700）。</p>
 *
 * <p>{@code rebillExcluded} は再請求しない純粋取消の印。全額返還（残額全額を含む）の
 * ときだけ指定でき、実績を月次締めの未請求チェックと請求生成の対象から外す。</p>
 */
@Data
public class InvoiceReturnRequest {
    private String subject;
    private String remarks;
    private List<Line> lines;
    private Boolean rebillExcluded;

    @Data
    public static class Line {
        /** 原請求書明細ID（t_invoice_item.id） */
        private Long originalItemId;
        /** 返還する税抜金額（原明細と同じ符号方向・円単位） */
        private BigDecimal amount;
    }
}
