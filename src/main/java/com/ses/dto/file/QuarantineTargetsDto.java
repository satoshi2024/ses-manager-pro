package com.ses.dto.file;

import java.util.List;

/**
 * 「全件の再検査」の対象。
 *
 * @param ids       対象（まだ検査していないもの、古い試みの順。上限まで）
 * @param remaining 上限を超えて今回は対象にしない件数
 */
public record QuarantineTargetsDto(List<Long> ids, long remaining) {
}
