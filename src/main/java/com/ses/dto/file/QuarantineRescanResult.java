package com.ses.dto.file;

/**
 * 1件の再検査の結果。
 *
 * @param id      対象
 * @param outcome CLEAN（安全と確認し公開した）・UNAVAILABLE（file の側の問題で検査できなかった）・ENGINE_UNAVAILABLE（検査の engine が使えない。
 *                残りは検査しない）・NOT_RUN（engine が使えない・時間の上限のため、検査していない。画面が続きを送る）・INFECTED（ウイルスの疑い）・REJECTED（拒否）・
 *                MISSING（file の実体が無い）・SKIPPED（対象外・検査中・既に公開済み）・CONFLICT（同時の別の再検査が先に別の結果に
 *                なった）・FAILED（処理できなかった）
 */
public record QuarantineRescanResult(Long id, String outcome) {
}
