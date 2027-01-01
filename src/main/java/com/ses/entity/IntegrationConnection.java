package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 外部サービス連携接続マスタ (m_integration_connection)。
 * tenant_id / legal_entity_id / provider / product 単位の接続と暗号化tokenを管理する。
 * V106.1 で token_version / refresh_lease_* 列を追加。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_integration_connection")
public class IntegrationConnection {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** テナントID */
    private String tenantId;

    /** 法人ID（NULL=共通） */
    private Long legalEntityId;

    /** プロバイダ (freee / csv / mock 等) */
    private String provider;

    /** プロダクト種別 (accounting / payroll 等) */
    private String product;

    /** 外部事業所ID (freee company_id等) */
    private Long externalCompanyId;

    /** 外部事業所/会社名 */
    private String companyName;

    /** 暗号化されたトークン情報JSON (accessToken, refreshToken等) */
    private String encryptedTokens;

    /** トークン有効期限 */
    private LocalDateTime expiresAt;

    /** 接続状態 (CONNECTED / REAUTH_REQUIRED / DISCONNECTED) */
    private String status;

    /** 接続実行ユーザーID */
    private Long connectedBy;

    /** 接続日時 */
    private LocalDateTime connectedAt;

    /** トークン最終リフレッシュ日時 */
    private LocalDateTime lastRefreshedAt;

    /**
     * トークン更新世代番号。multi-node Token Refresh の 3段階リース CAS で使用する。
     * Step 1 のリース獲得条件と Step 3 の Fencing CAS 条件の双方で参照する。
     * V106.1 追加列。
     */
    @Builder.Default
    private Integer tokenVersion = 1;

    /**
     * トークン更新排他リースUUID。
     * Step 1 でリース獲得に成功したノードが書き込み、Step 3 の Fencing CAS で照合する。
     * NULL = リース非保有（待機可能）。V106.1 追加列。
     */
    private String refreshLeaseToken;

    /**
     * トークン更新排他リース期限。
     * NOW() > refresh_lease_expires_at の場合はリース失効とみなし他ノードが獲得可能。
     * V106.1 追加列。
     */
    private LocalDateTime refreshLeaseExpiresAt;

    /**
     * 接続ごとの送信抑制期限（#1711）。freeeの利用制限（403）やレート制限（429）を
     * 受けたら、この時刻までこの接続の送信を止める。NULL = 抑制なし。
     */
    private LocalDateTime sendSuspendedUntil;

    /**
     * 送信抑制の種別（#1711）: FORBIDDEN_SUSPECT（読み取りの403が利用制限の可能性。
     * 期限後に1件だけ試し、再び403なら権限誤りと確定する）/ FORBIDDEN_SUSPECT_WRITE
     * （書き込みの403。同上だが読み取りの成功では消えず、書き込みの成功でだけ消える）/
     * FORBIDDEN_CONFIRMED（読み取りの権限確定。GET成功で消える）/
     * FORBIDDEN_CONFIRMED_WRITE（書き込みの権限確定。書き込みの成功でだけ消える）/
     * RATE_LIMITED（429）。NULL = 抑制なし。
     */
    private String sendSuspensionKind;

    /** API呼び出し回数の集計日（#1716）。 */
    private java.time.LocalDate apiCallDate;

    /** 集計日のAPI呼び出し回数（#1716）。日次上限の接近を管理者へ知らせるために数える。 */
    @Builder.Default
    private Integer apiCallCount = 0;

    /** 日次上限の通知を出した日（#1716。1日1回まで）。 */
    private java.time.LocalDate apiDailyLimitAlertedDate;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deletedFlag;

    @Version
    private Integer version;

    /**
     * 生成列 legal_entity_key / external_company_key / active_slot はMyBatis-Plusの自動INSERT/UPDATEから除外する。
     * MySQL 生成列は INSERT 時に値を指定できないため exist = false で除外。
     */
    @TableField(exist = false)
    private Long legalEntityKey;

    @TableField(exist = false)
    private Long externalCompanyKey;

    @TableField(exist = false)
    private Integer activeSlot;

    /**
     * freee接続で、連携自体が有効か（freee.enabled。#1183）。接続一覧APIが表示用に付ける
     * 非永続項目で、falseなら接続行が残っていても「使わない構成」と表示し通信しない。
     * freee以外の接続ではnull。
     */
    @TableField(exist = false)
    private Boolean providerEnabled;
}
