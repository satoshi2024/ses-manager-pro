package com.ses.dto.attendance.overtime;

/**
 * 要員の36協定の適用区分（#1131）。
 *
 * @param exempt null=未確認、false=適用対象、true=適用除外
 */
public record OvertimeApplicabilityDto(Long engineerId, String engineerName, String employmentType,
                                       Boolean exempt) {
}
