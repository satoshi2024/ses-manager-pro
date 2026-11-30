package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理者1名が画面で変える設定（{@code t_feature_enablement_setting}、V203・V204。変えられる key は
 * {@code FeatureEnablementSettingRules}）。値を未設定へ戻す更新は {@code UpdateWrapper.set(col, null)} で名指しする。
 */
@Data
@TableName("t_feature_enablement_setting")
public class FeatureEnablementSetting {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    private String settingKey;

    /** 値（NULL は未設定）。 */
    private String settingValue;

    private Integer version;

    /** 変えた管理者。 */
    private Long changedBy;

    private LocalDateTime changedAt;
}
