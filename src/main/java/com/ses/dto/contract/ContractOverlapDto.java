package com.ses.dto.contract;

import java.time.LocalDate;
import java.util.List;

/**
 * 同じ要員の稼働中の契約との期間の重なり（#1274）。
 *
 * @param contracts   閲覧できる契約
 * @param hiddenCount 閲覧範囲の外にある契約の件数
 */
public record ContractOverlapDto(List<Item> contracts, int hiddenCount) {

    public record Item(String contractNo, LocalDate startDate, LocalDate endDate) {
    }
}
