package com.ses.dto.user;

import com.ses.entity.SysUser;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.springframework.beans.BeanUtils;

/**
 * 利用者の作成・更新の入力。対象が管理者の操作の理由を足す（列ではない）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = false)
public class SysUserWriteRequest extends SysUser {

    /** 対象が管理者の操作の理由（role の付与・変更・パスワードの設定。それ以外は不要）。 */
    private String operationReason;

    /** 作成と同時に紐付ける要員（ロールが要員の時だけ。省略できる。#1601）。 */
    private Long engineerId;

    /** 作成と同時に登録する主所属（ロールが営業・HR・マネージャーの時だけ。省略できる。#1601）。 */
    private Long organizationId;

    /** 保存に使う entity（理由を持たない）。 */
    public SysUser toEntity() {
        SysUser entity = new SysUser();
        BeanUtils.copyProperties(this, entity);
        return entity;
    }
}
