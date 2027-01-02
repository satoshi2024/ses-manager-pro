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

    /**
     * 伏せ字項目（Webhook URL）の現在値のfingerprint。一覧では値の代わりにこれを返し、
     * 画面は保存時に {@link #expectedValueFingerprint} として送り返す。値を出さずに
     * 「画面を開いた後に別の管理者が変えたか」だけを比べるため（PR #1702 review 低2）。
     * DB列ではない。
     */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    private String valueFingerprint;

    /**
     * 一覧で返す入力の規則（型・範囲・選択肢）。確認コードを求める前に画面で形式を確かめるために使う（#1844）。
     * DB列ではない。保存時の検証はサーバー側が正。
     */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    private java.util.Map<String, Object> inputRule;

    /** 一括保存で画面を開いた時の伏せ字項目のfingerprint。DB列ではない。 */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String expectedValueFingerprint;

    /** expectedValueFingerprint が送られてきたか（null送信と未送信を区別する）。 */
    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean expectedValueFingerprintProvided;

    public void setExpectedValueFingerprint(String expectedValueFingerprint) {
        this.expectedValueFingerprint = expectedValueFingerprint;
        this.expectedValueFingerprintProvided = true;
    }
}
