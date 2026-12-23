package com.ses.service;

import com.ses.dto.dispatch.EngineerDispatchEmploymentListDto;
import com.ses.dto.dispatch.EngineerDispatchEmploymentSaveRequest;
import com.ses.entity.EngineerDispatchEmployment;

/**
 * 派遣労働者の雇用条件（#1021）。要員詳細の「派遣の雇用条件」欄の履歴管理。
 *
 * <p>権限: 編集は管理者・HR、マネージャーは参照のみ、営業・要員は不可。
 * 画面で隠すだけでなく、ここでも必ず確かめる。対象要員の範囲は
 * {@code DataScopeService.assertAllowedEngineer} で確かめる。</p>
 *
 * <p>BP要員（自社で雇用していない人）は登録・変更を拒否する。
 * 無期／有期は雇用形態から推測せず、明示登録された値だけを持つ。</p>
 */
public interface EngineerDispatchEmploymentService {

    EngineerDispatchEmploymentListDto list(Long engineerId);

    EngineerDispatchEmployment create(Long engineerId, EngineerDispatchEmploymentSaveRequest request);

    EngineerDispatchEmployment update(Long engineerId, Long id, EngineerDispatchEmploymentSaveRequest request);

    /** versionが無い・古い削除は409にする。 */
    void delete(Long engineerId, Long id, Integer version);
}
