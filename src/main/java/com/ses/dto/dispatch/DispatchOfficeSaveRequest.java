package com.ses.dto.dispatch;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * 派遣元事業所の登録・変更リクエスト（#1020）。
 * 検証メッセージはbundleのkeyで書き、利用者の言語で返す。
 * 長さの上限は {@code m_dispatch_office} の列定義とそろえる。
 */
@Data
public class DispatchOfficeSaveRequest {

    /** 法人ID（外部参照値。任意）。 */
    private Long legalEntityId;

    @NotBlank(message = "dispatchMgmt.validation.nameRequired")
    @Size(max = 200, message = "dispatchMgmt.validation.nameTooLong")
    private String name;

    @Size(max = 500, message = "dispatchMgmt.validation.addressTooLong")
    private String address;

    @Size(max = 50, message = "dispatchMgmt.validation.phoneTooLong")
    @jakarta.validation.constraints.Pattern(regexp = com.ses.dto.crm.LeadSaveRequest.PHONE_PATTERN,
            message = "error.common.phoneInvalid")
    private String phone;

    /** 派遣事業の許可番号（任意。値が無い項目を推測で埋めない）。 */
    @Size(max = 100, message = "dispatchMgmt.validation.licenseNumberTooLong")
    private String licenseNumber;

    /** 許可の有効期間の末日（任意）。日付として読めない値はJSON変換の段階で400になる。 */
    private LocalDate licenseValidTo;

    /** 事業年度の末月（任意、1〜12）。 */
    @Min(value = 1, message = "dispatchMgmt.validation.fiscalYearEndMonthRange")
    @Max(value = 12, message = "dispatchMgmt.validation.fiscalYearEndMonthRange")
    private Integer fiscalYearEndMonth;

    /**
     * 法定帳票の長文項目の既定文（#1024）。初期値は空で、
     * 法的な文案をシステムが勝手に決めない。契約ごとに直せる。
     */
    @Size(max = 10000, message = "dispatchMgmt.validation.defaultTextTooLong")
    private String defaultComplaintHandlingDetail;

    @Size(max = 10000, message = "dispatchMgmt.validation.defaultTextTooLong")
    private String defaultContractTerminationStabilityDetail;

    @Size(max = 10000, message = "dispatchMgmt.validation.defaultTextTooLong")
    private String defaultDisputePreventionDetail;

    /** 既定の事業所にするか。明示指定を尊重し、既定が無い状態も許す。 */
    private Boolean defaultFlag;

    /** ACTIVE / INACTIVE（未指定はACTIVE）。 */
    @Pattern(regexp = "ACTIVE|INACTIVE", message = "dispatchMgmt.validation.statusInvalid")
    private String status;

    /** 変更時の楽観ロック用version（登録時は不要）。 */
    private Integer version;
}
