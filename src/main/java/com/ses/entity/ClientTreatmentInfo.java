package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 派遣先からの待遇情報（#1026、派遣法26条7項）。契約の前に受け取る。
 * 変わったときは上書きせず新しい行を足す（更新・削除のAPIは作らない）。
 * 受領ファイルは文書台帳（CLIENT_TREATMENT_INFO）へ入れる。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_client_treatment_info")
public class ClientTreatmentInfo extends BaseEntity {

    private String tenantId;

    private Long contractId;

    /** LABOR_AGREEMENT / CLIENT_EQUAL_BALANCED。 */
    private String treatmentScheme;

    /** 派遣先から受け取った日。 */
    private LocalDate receivedDate;

    /** 内容の要点。 */
    private String summary;

    /** 受領ファイルの文書台帳ID。 */
    private Long documentId;

    /** 受領ファイルの保存名（FileReferenceProvider照合用）。 */
    private String fileName;
}
