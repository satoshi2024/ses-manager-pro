package com.ses.dto.compliance;
import com.ses.dto.common.OptionDto;
import com.ses.entity.ContractComplianceProfile;
import lombok.Data;

import java.util.List;

/**
 * 契約compliance profile詳細レスポンス（T063 A1）。
 * profileはroleに応じてmask済み（管理者/HR=full、マネージャー=P1_MASK、営業=P2_LIMITED）。
 * findingsはcompliance menu権限（管理者/マネージャー）がある場合のみ含む（design §5.3）。
 */
@Data
public class ContractComplianceProfileDetailDto {

    private Long contractId;
    private String contractType;
    private String contractNo;
    private String engineerName;
    private String customerName;
    private String projectName;

    private ContractComplianceProfile profile;
    private boolean profileExists;
    private List<com.ses.entity.ComplianceFinding> findings;

    /** 就業事業所選択肢（契約の顧客に属する有効なもの。現在選択中は無効でも含む。#1020） */
    private List<OptionDto> workplaces;

    /** 組織単位選択肢（#1020。workplaceIdで就業事業所に紐付け、画面で絞り込む） */
    private List<WorkplaceUnitOptionDto> workplaceUnits;

    /** 派遣元事業所選択肢（#1020。有効なもの。現在選択中は無効でも含む） */
    private List<OptionDto> dispatchOffices;

    /** 組織単位の選択肢（id・名称・所属就業事業所）。 */
    @Data
    @lombok.AllArgsConstructor
    @lombok.NoArgsConstructor
    public static class WorkplaceUnitOptionDto {
        private Long id;
        private String name;
        private Long workplaceId;
    }

    /** 事業報告の業務の分類の選択肢（日本標準職業分類の中分類。#1028） */
    private List<BusinessClassificationOptionDto> businessClassifications;

    /** 業務分類の選択肢（番号・名称）。 */
    @Data
    @lombok.AllArgsConstructor
    @lombok.NoArgsConstructor
    public static class BusinessClassificationOptionDto {
        private String code;
        private String name;
    }

    /** 顧客担当者選択肢（契約の顧客に属するもの。指揮命令者・派遣先責任者で共用、#576） */
    private List<OptionDto> customerContacts;

    /** 派遣元責任者選択肢（有効な社内ユーザー、#576） */
    private List<OptionDto> dispatchResponsibleUsers;

    /** 36協定選択肢（有効期間で表示、#576） */
    private List<OptionDto> overtimeAgreements;

    /** 労使協定の選択肢（有効なもの。現在選択中は期限切れでも含む。管理者・HRだけ、#1026） */
    private List<OptionDto> laborAgreements;

    /** 選択した協定の有効期間の末日（マネージャーにも見せる。営業には出さない、#1026） */
    private java.time.LocalDate laborAgreementValidTo;

    /** FULL / MASK / LIMITED。masked roleがsensitive fieldを保存できないことを画面へ渡す。 */
    /** 抵触日の計算結果と理由（#1025）。派遣契約以外はnull。 */
    private LimitationAssessmentDto limitationAssessment;

    private String maskLevel;
    private boolean canEdit;

    /** 休憩（複数可、#1024）。t_compliance_break_detail の現在値。無ければ旧1件の値。 */
    private List<ContractComplianceProfileSaveDto.BreakDetailDto> breakDetails;

    /**
     * 派遣元事業所ごとの既定文（#1024。事業所ID→既定文）。
     * 長文項目は機微のため管理者・HRだけに返す。既定文は空のことがある。
     */
    private java.util.Map<Long, OfficeDefaultTextsDto> dispatchOfficeDefaultTexts;

    /** 事業所の既定文3種。 */
    @Data
    @lombok.AllArgsConstructor
    @lombok.NoArgsConstructor
    public static class OfficeDefaultTextsDto {
        private String complaintHandlingDetail;
        private String contractTerminationStabilityDetail;
        private String disputePreventionDetail;
    }

    /**
     * 原価閲覧権限（contract.cost.view）の有無（#868）。BP注文書の発行・PDF取得は
     * サーバが403で拒否するため、画面はこのフラグで発行/PDFボタンの表示を決める
     * （契約詳細DTOの canViewCost と同じ意味）。controller が認証から設定する。
     */
    private boolean canViewCost;
}
