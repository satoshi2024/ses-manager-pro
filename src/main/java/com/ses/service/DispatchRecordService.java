package com.ses.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.dispatch.DispatchRecordBulkTrainingRequest;
import com.ses.dto.dispatch.DispatchRecordDto;
import com.ses.dto.dispatch.DispatchRecordOptionsDto;
import com.ses.dto.dispatch.DispatchRecordSaveRequest;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣の記録（苦情・教育訓練・キャリアコンサルティング・雇用安定措置）（#1022）。
 *
 * <p>4区分とも追記専用で、訂正は CORRECTED、取消は CANCELLED の新しい行を足す。
 * 一覧は最後の有効な行だけを返し、履歴で元の行までたどれる。</p>
 *
 * <p>権限: 管理者とHRは全部、マネージャーは区分と日付だけ（本文を応答へ含めない）、
 * 営業と要員は403。本文は通知・監査ログ・エラー文・アプリログへ入れない。</p>
 */
public interface DispatchRecordService {

    /** 契約配下の一覧（有効行のみ。苦情は未処理の案件を先に出す）。 */
    List<DispatchRecordDto> listByContract(Long contractId, String kind);

    DispatchRecordDto createByContract(Long contractId, String kind, DispatchRecordSaveRequest request);

    DispatchRecordDto correctByContract(Long contractId, String kind, String eventId,
                                        DispatchRecordSaveRequest request);

    DispatchRecordDto cancelByContract(Long contractId, String kind, String eventId,
                                       DispatchRecordSaveRequest request);

    /** 訂正・取消の履歴（元の行から最後の行まで）。 */
    List<DispatchRecordDto> historyByContract(Long contractId, String kind, String eventId);

    /**
     * 全体の一覧。要員・派遣先・契約・期間・区分で絞れる。
     * kind が空なら4区分をまとめて返す。1ページの件数は PageUtils.safePage で上限を掛ける。
     */
    Page<DispatchRecordDto> listOverall(String kind, Long workerId, Long customerId, Long contractId,
                                        LocalDate from, LocalDate to, long current, long size);

    DispatchRecordDto createOverall(String kind, DispatchRecordSaveRequest request);

    DispatchRecordDto correctOverall(String kind, String eventId, DispatchRecordSaveRequest request);

    DispatchRecordDto cancelOverall(String kind, String eventId, DispatchRecordSaveRequest request);

    List<DispatchRecordDto> historyOverall(String kind, String eventId);

    /** 教育訓練を複数要員へ一括登録する。1人でも範囲外なら全部を取り消す。 */
    List<DispatchRecordDto> createTrainingsBulk(DispatchRecordBulkTrainingRequest request);

    /** 記録タブの選択肢（要員・派遣先・派遣契約・訓練講座）。 */
    DispatchRecordOptionsDto options();

    /** 契約に派遣の記録が1件でもあるか（取消済みの行も数える）。契約削除の停止に使う。 */
    boolean hasAnyRecordForContract(Long contractId, String tenantId);
}
