package com.ses.service.gl;

import com.ses.dto.gl.GlComparisonDtos.ComparisonView;
import com.ses.dto.gl.GlComparisonDtos.MappingSaveRequest;
import com.ses.dto.gl.GlComparisonDtos.MappingView;
import com.ses.dto.gl.GlComparisonDtos.ReasonSaveRequest;

import java.io.InputStream;
import java.util.List;

/**
 * freee との月次比較（AC-10 #1574 比較部分）。
 *
 * <p>第1期は freee が正式な帳簿、本システムは比べるための控え。科目対応表・試算表比較
 * （API 取込と CSV 取込）・仕訳1件比較・差の理由・一致の記録までを担う。
 * 切り替え確認表・送信停止・保存手順（段8）は含まない。</p>
 */
public interface GlFreeeComparisonService {

    List<MappingView> listMappings(Long legalEntityId);

    MappingView saveMapping(MappingSaveRequest request);

    void deleteMapping(Long mappingId);

    /** freee API（trial_bs / trial_pl）から対象月の試算表を取り込み、取込値と日時を残す。 */
    ComparisonView importTrialFromApi(Long legalEntityId, String targetMonth);

    /** freee から出した試算表 CSV（BS・PL を1ファイル、区分列で判別）を取り込む。 */
    ComparisonView importTrialFromCsv(Long legalEntityId, String targetMonth, InputStream csv);

    /** freee 側に科目行が無い区分（BS または PL）を「0件」として記録する（CSV 運用用）。 */
    ComparisonView recordEmptyTrial(Long legalEntityId, String targetMonth, String reportType);

    /** freee 仕訳帳 CSV を取り込み、仕訳1件ずつの対応付けに使う。 */
    ComparisonView importJournalFromCsv(Long legalEntityId, String targetMonth, InputStream csv);

    ComparisonView getComparison(Long legalEntityId, String targetMonth);

    /**
     * accountId を付けると、その科目の取込済み freee 明細の一覧
     * （journal.accountLines、対応済み・片方のみの両方）も返す（GL-39）。
     */
    ComparisonView getComparison(Long legalEntityId, String targetMonth, Long accountId);

    /** 差の理由とメモを保存する。数値が変わると理由は効かなくなる（指紋で判定）。 */
    ComparisonView saveReason(ReasonSaveRequest request);

    /** 理由の無い差が0件の月を「一致」と記録する。 */
    ComparisonView agree(Long legalEntityId, String targetMonth);
}
