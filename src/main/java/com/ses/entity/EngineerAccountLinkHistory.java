package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 要員↔ログインアカウント紐付けの解除履歴（V224）。
 *
 * <p>退社等で紐付けを解除しても記録を消さないため、解除時に
 * {@code t_engineer_account_link} の行をここへ移してから外す。
 * 現行の紐付けは従来どおり {@code t_engineer_account_link}（UNIQUE）だけを見るため、
 * 復職で同じ要員を再び紐付けられる。</p>
 */
@Data
@TableName("t_engineer_account_link_history")
public class EngineerAccountLinkHistory {
    private String tenantId;
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long engineerId;
    private Long sysUserId;
    private Long linkedBy;
    private LocalDateTime linkedAt;
    private LocalDateTime unlinkedAt;
    private Long originalLinkId;
}
