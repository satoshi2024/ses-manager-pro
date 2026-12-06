package com.ses.dto.file;

/**
 * 隔離中の file の件数。
 *
 * @param total       隔離中の全て
 * @param rescannable 「全件の再検査」の対象（検査待ち・検査できなかったもの）
 * @param infected    ウイルスの疑いのあるもの
 */
public record QuarantineSummaryDto(long total, long rescannable, long infected) {
}
