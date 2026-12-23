package com.ses.service;

import com.ses.dto.workplace.WorkplaceDto;
import com.ses.dto.workplace.WorkplaceLimitationNoticeCreateRequest;
import com.ses.dto.workplace.WorkplaceLimitationNoticeDto;
import com.ses.dto.workplace.WorkplaceSaveRequest;
import com.ses.dto.workplace.WorkplaceUnitDto;
import com.ses.dto.workplace.WorkplaceUnitSaveRequest;

import java.util.List;

/**
 * 顧客配下の就業事業所・組織単位・抵触日通知（#1020）。
 * 読取は管理者・HR・マネージャー・営業、書込は管理者・HR・マネージャーだけ。
 * 画面で隠すだけにせず、ここで必ずロールとデータスコープを確かめる。
 */
public interface WorkplaceService {

    /** 事業所一覧。各行に units と limitationNotices を含む。 */
    List<WorkplaceDto> list(Long customerId);

    WorkplaceDto create(Long customerId, WorkplaceSaveRequest request);

    /** 更新は version 必須。不一致は409で上書きしない。 */
    WorkplaceDto update(Long customerId, Long workplaceId, WorkplaceSaveRequest request);

    /** 使用中（profile・有効な責任者割当）は理由付き409。削除は論理削除。 */
    void delete(Long customerId, Long workplaceId, Integer version);

    WorkplaceUnitDto createUnit(Long customerId, Long workplaceId, WorkplaceUnitSaveRequest request);

    WorkplaceUnitDto updateUnit(Long customerId, Long workplaceId, Long unitId,
                                WorkplaceUnitSaveRequest request);

    /** profile が使用中の組織単位は409。削除は論理削除。 */
    void deleteUnit(Long customerId, Long workplaceId, Long unitId, Integer version);

    List<WorkplaceLimitationNoticeDto> listLimitationNotices(Long customerId, Long workplaceId);

    /** 抵触日通知は追記だけ。更新・削除は無い。 */
    WorkplaceLimitationNoticeDto createLimitationNotice(Long customerId, Long workplaceId,
                                                        WorkplaceLimitationNoticeCreateRequest request);
}
