package com.ses.dto.leave;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalTime;

/** 休暇申請のread DTO。内部entityを直接公開しない。 */
@Data
public class LeaveDto {
    private Long id;
    private Long engineerId;
    private String engineerName;
    private String leaveType;
    private LocalDate startDate;
    private LocalDate endDate;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime startTime;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime endTime;
    private Integer requestedMinutes;
    private String reason;
    private String status;
    private String approvalStatus;
    /** 最新の取消申請（leave.cancel）の承認status。取消申請が無ければnull（#646）。 */
    private String cancelApprovalStatus;
    /** 却下・差戻しの理由（承認コメント）。承認statusがrejected/returnedのときだけ入る（#734）。 */
    private String approvalComment;
    /** 取消申請の却下・差戻しの理由。同上（#734）。 */
    private String cancelApprovalComment;
    /** 出勤記録・勤怠承認済の月と競合しているか（#1134。申請中・差戻しのみ判定）。 */
    private boolean attendanceConflict;
    private Long approvalRequestId;
    /** 代行申請の代行者（#1757）。本人申請はnull。 */
    private Long proxyUserId;
    private String proxyUserName;
    private Integer version;
}
