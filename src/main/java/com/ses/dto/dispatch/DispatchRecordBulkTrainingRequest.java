package com.ses.dto.dispatch;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/**
 * 教育訓練の複数要員一括登録（#1022）。要員ごとに1行作り、
 * event_id は {@code eventId + ":" + workerId} にする。1人でも範囲外なら全部を取り消す。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class DispatchRecordBulkTrainingRequest extends DispatchRecordSaveRequest {

    @NotEmpty(message = "dispatchRecord.validation.workerIdsRequired")
    private List<Long> workerIds;
}
