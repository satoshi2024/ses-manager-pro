package com.ses.service.interview;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 面談の共通予定（#1254）・候補日/案内メール/通知（#1255）。 */
public interface InterviewService {

    Page<InterviewDto> list(String subjectType, String status, Long organizerUserId, String kind,
                            LocalDateTime from, LocalDateTime to, long current, long size);

    /** 対象の名前（要員・候補者・案件）でも絞り込める一覧（#1345）。 */
    Page<InterviewDto> list(String subjectType, String status, Long organizerUserId, String kind,
                            LocalDateTime from, LocalDateTime to, String subjectName,
                            long current, long size);

    InterviewDto detail(Long id);

    /** 面談の対象を名前で選ぶための候補。見える範囲は一覧と同じ。 */
    List<SubjectOption> subjectOptions(String subjectType);

    InterviewDto create(SaveRequest request);

    InterviewDto update(Long id, SaveRequest request);

    InterviewDto confirm(Long id, Integer version);

    InterviewDto reschedule(Long id, LocalDateTime startAt, LocalDateTime endAt, Integer version);

    InterviewDto complete(Long id, String resultMemo, Integer version);

    InterviewDto cancel(Long id, Integer version);

    /** 取消済みの面談を削除する（#1753）。 */
    void delete(Long id, Integer version);

    InterviewDto noShow(Long id, Integer version);

    /** 対象（提案/候補者）の次の面談。無ければ null。範囲外は 404。 */
    InterviewDto nextForSubject(String subjectType, Long subjectId);

    /** 対象の今後の予定（調整中/確定）件数と一括取消（段階が終結したときの確認用）。 */
    long futureCount(String subjectType, Long subjectId);

    int cancelFuture(String subjectType, Long subjectId);

    /** 要員本人: 自分が参加者の予定だけ（社内/結果メモなし）。 */
    List<MyInterviewDto> myInterviews(Long engineerId);

    // ---- 候補日（#1255） ----
    List<SlotDto> slots(Long scheduleId);

    List<SlotDto> addSlots(Long scheduleId, List<SlotInput> slots);

    InterviewDto confirmSlot(Long scheduleId, Long slotId, Integer version);

    String slotCopyText(Long scheduleId, String language);

    // ---- 案内メール（#1255） ----
    MailPreview mailPreview(Long scheduleId, MailRequest request);

    List<MailResultDto> sendMail(Long scheduleId, MailRequest request);

    List<MailResultDto> mailHistory(Long scheduleId);

    /** 前日17時/開始前通知のdispatch（定期実行と試験から呼ぶ）。送信件数を返す。 */
    int dispatchReminders(LocalDateTime nowTokyo);

    /** 1on1確定時に時刻付き予定を作って結び付ける（#1255）。既にあれば更新する。 */
    void linkOneOnOneSchedule(Long oneOnOneId, LocalDateTime startAt, LocalDateTime endAt,
                              String locationType, String locationText, String meetingUrl);

    void cancelOneOnOneSchedule(Long oneOnOneId);

    void completeOneOnOneSchedule(Long oneOnOneId);

    record ParticipantInput(String participantType, Long participantId, String displayName, String email) {
    }

    record SaveRequest(String subjectType, Long subjectId, String kind, Integer roundNo,
                       String expectedContractForm, Boolean workerRequested, LocalDate workerRequestedDate,
                       LocalDateTime startAt, LocalDateTime endAt, String locationType,
                       String locationText, String meetingUrl, Long organizerUserId,
                       @com.fasterxml.jackson.annotation.JsonAlias("notes") String internalMemo,
                       String resultMemo, Integer version,
                       List<ParticipantInput> participants) {
    }

    record ParticipantDto(Long id, String participantType, Long participantId, String displayName,
                          String email, boolean external,
                          /** 退社済みで、面談の日が退職日より後のときの退職日（#1510）。それ以外はnull。 */
                          LocalDate resignedAt) {
    }

    record InterviewDto(Long id, String subjectType, Long subjectId, String kind, Integer roundNo,
                        String expectedContractForm, Boolean workerRequested, LocalDate workerRequestedDate,
                        LocalDateTime startAt, LocalDateTime endAt, String locationType, String locationText,
                        String meetingUrl, String status, Long organizerUserId, String internalMemo,
                        String resultMemo, String calendarUid, Integer calendarSequence, Integer version,
                        List<ParticipantDto> participants, List<String> warnings,
                        Long lastMailDeliveryId, String lastMailStatus, String subjectName, String organizerName,
                        /** 対象の要員が退社済みで、面談の日が退職日より後のときの退職日（#1510）。それ以外はnull。 */
                        LocalDate subjectResignedAt) {
    }

    record SubjectOption(Long id, String name) {
    }

    record MyInterviewDto(Long id, String kind, LocalDateTime startAt, LocalDateTime endAt,
                          String locationType, String locationText, String meetingUrl, String status) {
    }

    record SlotInput(LocalDateTime startAt, LocalDateTime endAt) {
    }

    record SlotDto(Long id, LocalDateTime startAt, LocalDateTime endAt, String status,
                   boolean busy, String busyReason) {
    }

    record MailRequest(String mailKind, List<Long> participantIds, Boolean showEngineerName,
                       String subject, String body) {
    }

    record MailPreview(String subject, String body, List<String> recipients, List<String> warnings) {
    }

    record MailResultDto(Long id, Long participantId, Long mailDeliveryId, String mailKind,
                         String recipient, String status, LocalDateTime sentAt,
                         String participantName) {
    }
}
