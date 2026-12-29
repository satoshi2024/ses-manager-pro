package com.ses.dto.contract;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 契約詳細の公開項目。tenant・監査・内部生成元はエンティティから分離する。 */
@Data
public class ContractDetailDto {
    private Long id;
    private String contractNo;
    private Long engineerId;
    // #1236: 編集モーダルが現在の要員を選択肢に保つための表示名と退社済み印。
    // 要員選択肢（/api/engineers/options）は退社済み・休職中を外すため、現在の要員が
    // 選択肢に無いと編集画面で空欄になり、別の要員を選ばないと保存できなかった。
    // 契約自体が見える利用者に、その契約の要員名だけを返す（一覧でも同じ名前が見える）。
    private String engineerName;
    private boolean engineerResigned;
    private Long projectId;
    private Long positionId;
    private Long customerId;
    private String contractType;
    private LocalDate startDate;
    private LocalDate endDate;
    private LocalDate contractDate;
    private String jobDescription;
    private String workLocation;
    private LocalDate inspectionDueDate;
    private LocalDate paymentDueDate;
    private String paymentMethod;
    private BigDecimal settlementHoursMin;
    private BigDecimal settlementHoursMax;
    private Integer settlementUnitMinutes;
    /** 精算方式（上下割／中間割／直接指定。#858） */
    private String settlementMethod;
    /** 超過単価（円/h。直接指定時の売単価側。#858） */
    private BigDecimal overUnitPrice;
    /** 控除単価（円/h。直接指定時の売単価側。#858） */
    private BigDecimal underUnitPrice;
    /** 超過単価（円/h。直接指定時の原価側。原価閲覧権限が無ければ null。#858） */
    private BigDecimal costOverUnitPrice;
    /** 控除単価（円/h。直接指定時の原価側。原価閲覧権限が無ければ null。#858） */
    private BigDecimal costUnderUnitPrice;
    private Boolean acceptanceRequired;
    private String acceptanceExemptionReason;
    private BigDecimal sellingPrice;
    private BigDecimal costPrice;
    // 原価閲覧権限（contract.cost.view）の有無。編集画面は原価欄の表示をこれで決める:
    // 原価の有無で決めると、権限があっても原価が未登録（null）の契約で欄が隠れ、
    // サーバが必須として400を返すのに入力できない（PR #663 review）。原価そのものは
    // 権限が無ければ null のままなので、この項目で金額は漏れない。
    private boolean canViewCost;
    /** 状態変更の申請のうち、まだ反映されていない最新のもの（#1595）。無ければnull。 */
    private ContractStatusRequestDto statusRequest;
    // #283: 編集モーダルが再表示・再送信する項目。欠けると空欄表示→次保存で
    // fractionRule が明示 null 送信され消える（ALWAYS 列）。quotationId は見積リンク用。
    private Long costCenterId;
    private String fractionRule;
    private Long quotationId;
    private String status;
    private String remarks;
    private Boolean directCommandFlag;
    private Integer autoRenew;
    private Long salesUserId;
    private String commissionBaseType;
    private BigDecimal commissionRate;
    private String renewalDecision;
    private Integer version;
    // #827: BP注文書（最新版）の注文番号と受領日時。未発行ならどちらも null。
    // 金額を含まないため原価閲覧権限による伏せ対象にはしない。
    private String bpOrderNo;
    private LocalDateTime bpOrderAcknowledgedAt;
}
