package com.ses.dto.file;

/**
 * 1件の再検査の結果。
 *
 * @param id      対象
 * @param outcome CLEAN（安全と確認し公開した）・UNAVAILABLE（検査できなかった）・INFECTED（ウイルスの疑い）・REJECTED（拒否）・
 *                MISSING（file の実体が無い）・SKIPPED（対象外・検査中・既に公開済み）・FAILED（処理できなかった）
 */
public record QuarantineRescanResult(Long id, String outcome) {
}
