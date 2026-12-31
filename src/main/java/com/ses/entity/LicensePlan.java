package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 有償ライセンスプランマスタエンティティ (m_license_plan)
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_license_plan")
public class LicensePlan extends BaseEntity {

    /**
     * プランコード (例: LIC-M365-E5, LIC-GITHUB-ENT)
     */
    @Size(max = 64, message = "error.license.validation.planCodeTooLong")
    private String planCode;

    /**
     * プラン名
     */
    @Size(max = 128, message = "error.license.validation.planNameTooLong")
    private String planName;

    /**
     * 外部システムID (m_external_account_system.id)
     */
    private Long systemId;

    /**
     * 購入ライセンス席数上限
     */
    @PositiveOrZero(message = "error.license.validation.seatLimitPositive")
    private Integer seatLimit;

    /**
     * 現在割当数 (CAS保護)
     */
    @Builder.Default
    @PositiveOrZero(message = "error.license.validation.allocatedCountNegative")
    private Integer allocatedCount = 0;

    /**
     * 1席あたり月額単価 (円)
     */
    @PositiveOrZero(message = "error.license.validation.costPerSeatNegative")
    @Digits(integer = 10, fraction = 2, message = "error.license.validation.costPerSeatDigits")
    private BigDecimal costPerSeat;

    /**
     * 費用負担組織/Cost Center ID
     */
    private Long costCenterId;

    /**
     * ライセンス契約満了日
     */
    private LocalDate expiryDate;

    /**
     * ステータス: ACTIVE, EXPIRED, TERMINATED
     */
    @Builder.Default
    @Size(max = 32, message = "error.license.validation.statusTooLong")
    private String status = "ACTIVE";

    /**
     * 楽観ロック用バージョン
     */
    // 既定値を置かない: 更新で版が送られていないこと（400）と版0を区別するため（#1696）。新規はserviceが0を入れる。
    @Version
    private Integer version;
}
