package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 要員↔ログインアカウント紐付け（現行の1件だけを持つ物理行）。
 * 解除した紐付けは {@link EngineerAccountLinkHistory}（V224）へ移して記録を残す。
 */
@Data
@TableName("t_engineer_account_link")
public class EngineerAccountLink {
    private String tenantId;
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long engineerId;
    private Long sysUserId;
    private Long linkedBy;
    private LocalDateTime linkedAt;
}
