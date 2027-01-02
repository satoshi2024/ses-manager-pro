package com.ses.service.impl;

import com.ses.mapper.DocumentNumberSequenceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 見積番号・注文番号の採番（#1854）。
 * 採番の行の lock は登録の transaction が終わるまで続くため、同時の登録は 1 件ずつ順に番号を受け取る。
 * 登録が失敗して戻った番号は、次の登録が使う。
 */
@Component
@RequiredArgsConstructor
public class DocumentNumberSequence {

    public static final String QUOTATION = "QUOTATION";
    public static final String SALES_ORDER = "SALES_ORDER";

    private final DocumentNumberSequenceMapper mapper;

    /**
     * 次の番号。
     *
     * @param existingMax 登録済みの番号の最大値（無ければ 0）。採番の行がまだ無い月や、行より進んだ番号がある時に使う
     */
    @Transactional(rollbackFor = Exception.class)
    public long next(String numberType, String numberMonth, long existingMax) {
        mapper.ensureRow(numberType, numberMonth, existingMax);
        mapper.increment(numberType, numberMonth);
        return mapper.selectLastNumber(numberType, numberMonth);
    }
}
