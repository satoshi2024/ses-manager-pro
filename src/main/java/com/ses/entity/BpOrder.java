package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * BP注文書（t_bp_order、#827）。
 *
 * <p>契約（t_contract）ごとに版を持つ。初版発行で採番した order_no を補充版でも引き継ぎ、
 * version_no を +1 して旧版を SUPERSEDED にする。書面の内容は発行時点の
 * {@code content_snapshot_json}（BpOrderSnapshot）に固定し、PDF正本は文書台帳
 * （document_id、種別 BP_ORDER）に置く。顧客名・売単価・粗利は snapshot にも入れない。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_bp_order")
public class BpOrder extends BaseEntity {

    /** テナントID（契約の tenant_id を写す）。 */
    private String tenantId;

    /** 法人境界（契約の legal_entity_id）。採番の一意範囲。 */
    private Long legalEntityId;

    /** 対象契約ID（t_contract.id）。 */
    private Long contractId;

    /** 宛先BP会社ID（m_bp_company.id）。要員の有効所属から解決する。 */
    private Long bpCompanyId;

    /** 注文書番号 PO-{注文日の年}-{id 4桁以上}。insert後に確定するため初版のinsert時点ではNULL。 */
    private String orderNo;

    /** 版番号（1=初版、2以降=補充版）。 */
    private Integer versionNo;

    /** 注文日（委託日）。既定は契約の contractDate、無ければ発行日。 */
    private LocalDate orderDate;

    /** ISSUED（最新版）/ SUPERSEDED（補充版に置き換えられた旧版）。 */
    private String status;

    /** 発行時点の書面内容（BpOrderSnapshot JSON）。 */
    private String contentSnapshotJson;

    /** 未定事項（UndecidedItem の JSON 配列。無ければNULL）。 */
    private String undecidedItemsJson;

    /** 注文書PDFの文書台帳ID（BP_ORDER）。 */
    private Long documentId;

    /** 注文請書PDFの文書台帳ID（BP_ORDER_ACK。upload受領時のみ）。 */
    private Long ackDocumentId;

    /** 交付日時。PORTAL交付は発行時、DOWNLOAD交付はPDF download時に記録する。 */
    private LocalDateTime deliveredAt;

    /** 交付方法 PORTAL / DOWNLOAD。 */
    private String deliveryMethod;

    /** 受領日時（ポータル受領または注文請書upload）。 */
    private LocalDateTime acknowledgedAt;

    /** 受領したポータルユーザーID。 */
    private Long acknowledgedBy;

    /** 受領方法 PORTAL / UPLOAD。 */
    private String ackMethod;

    /** 楽観ロック用バージョン。 */
    @Version
    private Integer version;
}
