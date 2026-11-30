package com.ses.dto.file;

import java.util.List;

/** 再検査の要求（1回に 10 件まで。画面が分けて送り、進み具合を出す）。 */
public record QuarantineRescanRequest(List<Long> ids) {
}
