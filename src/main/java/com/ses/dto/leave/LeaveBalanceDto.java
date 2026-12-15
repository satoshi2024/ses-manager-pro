package com.ses.dto.leave;

import lombok.Data;

/** 休暇残数照会のread DTO。external正の場合はmode=externalで残数は参照しない。 */
@Data
public class LeaveBalanceDto {
    private String leaveType;
    private Integer balanceMinutes;
    /** 申請中・差戻し（却下・取下げを除く）の合計分。internal正のときだけ入る（#644）。 */
    private Integer pendingMinutes;
    private String mode;
}
