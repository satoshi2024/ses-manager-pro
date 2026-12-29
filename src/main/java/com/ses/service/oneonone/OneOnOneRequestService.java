package com.ses.service.oneonone;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.time.LocalDate;
import java.util.List;

/**
 * 1on1申請/実施記録サービス（T092 / engineer-self-service-portal-v2 B2）。
 * 状態機械: 申請→日程確定→実施済 / 取消（状態CAS。design §6.3）。
 * private_note_ref（confidential相談）はHR/管理者のみ可視。通常のDTOには出さない（design §5/§6.2）。
 */
public interface OneOnOneRequestService {

    String STATUS_REQUESTED = "申請";
    String STATUS_SCHEDULED = "日程確定";
    String STATUS_DONE = "実施済";
    String STATUS_CANCELLED = "取消";

    /** 本人（要員） */
    Page<OneOnOneDto> pageOwn(Long engineerId, String status, long current, long size);

    OneOnOneDto detailOwn(Long engineerId, Long id);

    OneOnOneDto create(Long engineerId, Long counterpartUserId, List<LocalDate> candidateDates);

    /** 申請可能な相手候補（担当営業・HR・上長マネージャー）。createの関係検証と同一母集団（#490）。 */
    List<CounterpartDto> counterpartCandidates(Long engineerId);

    /** 本人による取消（申請中のみ可能。日程確定後は相手方との調整のため管理側取消を使用）。 */
    OneOnOneDto cancelOwn(Long engineerId, Long id);

    /** 管理 */
    Page<OneOnOneDto> pageManagement(String engineerName, String status, long current, long size);

    OneOnOneDto detailManagement(Long id);

    /**
     * 管理側（HR・管理者・マネージャー・営業）からの登録（#1597）。要員は自分の閲覧範囲に限り、
     * 相手と候補日の条件は本人の申請（create）と同じ。登録後は「申請」から日程確定へ進める。
     */
    OneOnOneDto createByManagement(Long engineerId, Long counterpartUserId, List<LocalDate> candidateDates);

    /** 管理側の登録で選べる相手（閲覧範囲の要員だけ）。 */
    List<CounterpartDto> counterpartCandidatesForManagement(Long engineerId);

    /** 日程確定（申請→日程確定。scheduled_atを固定）。 */
    OneOnOneDto schedule(Long id, LocalDate scheduledAt);

    /**
     * 時刻付き日程確定（#1255）。開始時刻・長さ・場所/URLを入れ、ONE_ON_ONE予定を結び付ける。
     * scheduledAt（日付）は予定の日付とそろえる。時刻なしの旧記録は日付表示のまま。
     */
    default OneOnOneDto schedule(Long id, java.time.LocalDateTime startAt, Integer durationMinutes,
                                 String locationType, String locationText, String meetingUrl) {
        return schedule(id, startAt == null ? null : startAt.toLocalDate());
    }

    /** 実施済（日程確定→実施済。本人公開noteを記録）。 */
    OneOnOneDto complete(Long id, String employeeVisibleNote);

    /** 取消（管理側。申請・日程確定のみ。理由は必須で管理側の記録に残す。#519）。 */
    OneOnOneDto cancel(Long id, String reason);

    /** confidential相談の保存・更新（HR/管理者のみ）。private_note_refを文書台帳(PRIVATE_NOTE)へ固定する。 */
    OneOnOneDto savePrivateNote(Long id, String note);

    record CounterpartDto(Long userId, String name, String role) {
    }

    record OneOnOneDto(Long id, Long engineerId, String engineerName, Long counterpartUserId,
                       String counterpartName, List<LocalDate> candidateDates, LocalDate scheduledAt,
                       String status, String employeeVisibleNote, String cancellationReason,
                       String privateNoteRef, java.time.LocalDateTime createdAt,
                       /** 機密相談欄を出してよいか（#1151追加。HR・指定管理者のみ真）。 */
                       boolean canEditPrivateNote) {
    }
}
