package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 開放単位の開放状態（{@code t_feature_enablement_state}、V203・V204）。行が無い開放単位は CLOSED として扱う。開いた管理者1名と
 * 理由・条件の要約を持つ。閉鎖・自動閉鎖・再開で NULL に戻す列は {@code UpdateWrapper.set(col, null)} で名指しする。
 */
@Data
@TableName("t_feature_enablement_state")
public class FeatureEnablementState {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    /** 開放単位の key（{@code Feature#name()}）。 */
    private String featureKey;

    /** CLOSED / OPEN / OPEN_PENDING_RESTART / AUTO_CLOSED / MANUALLY_CLOSED。 */
    private String state;

    private Integer version;

    /** 開いた管理者。 */
    private Long openedBy;

    private LocalDateTime openedAt;

    /** 開いた理由（個人名・連絡先を書かない。監査・履歴・log には入れない）。 */
    private String openReason;

    /** 開いた時の条件の code と成否だけ（値・氏名を含めない）。 */
    private String openConditionSummary;

    /** 開いた時の設定の指紋（設定の変化の検出に使う開放単位だけ）。 */
    private String configFingerprint;

    /** 設定の指紋の正規形の版。 */
    private String configFingerprintFormat;

    private LocalDateTime restartAppliedAt;

    private String closedReason;

    private Long closedBy;

    private LocalDateTime closedAt;

    /** 評価できない状態の始まり（全 instance が snapshot で共有する一時の閉鎖）。 */
    private LocalDateTime unverifiableSince;

    private String unverifiableReason;

    private LocalDateTime updatedAt;
}
