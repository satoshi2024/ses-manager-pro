package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 客先工数差異の確認記録（#1689）。tenant×要員×月で1行。
 *
 * <p>以前は全要員・全月の確認が {@code m_system_config} の
 * {@code attendance.discrepancy.confirmed} 1行のJSONに入っており、確認のたびに
 * 全体を読んで書き戻すため、同時保存で片方の記録が消えた。V306で専用表へ移した。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_attendance_discrepancy_confirmation")
public class AttendanceDiscrepancyConfirmation implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long engineerId;
    /** YYYY-MM */
    private String workMonth;
    private String reason;
    private Long confirmedBy;
    private LocalDateTime confirmedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
