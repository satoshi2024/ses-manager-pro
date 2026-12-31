package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * システム設定エンティティ（m_system_config）。
 * 主キーは文字列の config_key。BaseEntityは継承しない（ID・論理削除・日時列を持たない）。
 */
@Data
@NoArgsConstructor
@TableName("m_system_config")
public class SystemConfig {

    @TableId(value = "config_key", type = IdType.INPUT)
    private String configKey;

    private String configValue;

    private String description;

    public SystemConfig(String configKey, String configValue, String description) {
        this.configKey = configKey;
        this.configValue = configValue;
        this.description = description;
    }

    /**
     * 一括保存（#1688）で画面を開いた時の値。DB列ではない。
     * 送られてきた行だけ、保存直前のDB値と比べて違えば409で全体を断る
     * （別の管理者の変更を古い画面の値で黙って戻さないため）。
     * 未送信（プログラムからの内部呼出し）は従来どおり無条件に書く。
     */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String expectedValue;

    /** expectedValue が送られてきたか（null送信と未送信を区別する）。 */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean expectedValueProvided;

    public void setExpectedValue(String expectedValue) {
        this.expectedValue = expectedValue;
        this.expectedValueProvided = true;
    }
}
