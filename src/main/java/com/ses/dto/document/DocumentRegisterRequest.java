package com.ses.dto.document;

import lombok.Builder;
import lombok.Data;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 文書登録リクエストDTO（生成文書・受領文書共通）。
 */
@Data
@Builder
public class DocumentRegisterRequest {

    /** 呼び出し側が提示できる検証済みtenant。実際の採用値はcontextと一致する場合のみ。 */
    private String tenantId;

    /** 呼び出し側で検証済みの法人境界。 */
    private Long legalEntityId;

    /** 文書種別コード（m_document_type.code） */
    private String documentType;

    /** 文書番号（任意） */
    private String documentNo;

    /** 文書タイトル（任意） */
    private String title;

    /** 相手先区分: CUSTOMER / BP / INTERNAL */
    private String counterpartyType;

    /** 相手先ID */
    private Long counterpartyId;

    /** 相手先名スナップショット（登録時に固定） */
    private String counterpartyNameSnapshot;

    /** 取引日 */
    private LocalDate transactionDate;

    /** 金額（円、任意） */
    private BigDecimal amount;

    /** 方向: OUTGOING / INCOMING / INTERNAL */
    private String direction;

    // ---- 版情報 ----

    /** 取得経路: GENERATED / RECEIVED / CLOUDSIGN_SIGNED / CLOUDSIGN_CERT / MANUAL */
    private String sourceType;

    /**
     * 業務一意キー（冪等制御用）。
     * 例: "INVOICE:123"（請求書ID=123のPDF）
     */
    private String businessKey;

    /** 版識別子（同一business_keyでの複数版区別） */
    private String versionDiscriminator;

    /**
     * 固定の識別子（{@link #versionDiscriminator}）で登録していた頃の版を、今の内容と同じとみなせる時刻。
     * 内容の指紋で版を分ける登録だけが使い、これより前に作られた旧い版には新しい版を足す（#1879）。
     */
    private java.time.LocalDateTime legacyVersionValidSince;

    /** 外部文書ID（CloudSign document_id等、任意） */
    private String externalId;

    /** 元ファイル名（表示・manifest用） */
    private String originalName;

    /** MIMEタイプ */
    private String contentType;

    /** 差替理由（訂正・差替時） */
    private String changeReason;

    /**
     * 作成者（内部sys_user ID。任意）。
     * 内部ログインuser以外（portal等）が登録する場合に明示指定する。
     * 未指定時は従来どおり認証userから自動補完される。
     */
    private Long createdBy;

    /** 監査主体。SYSTEM/PROVIDER登録ではcreatedByを要求しない。 */
    private ActorType actorType;

    /** 監査チャネル。actorTypeとの組み合わせをサービス境界で検証する。 */
    private ConfirmationSource confirmationSource;

    /** 人間主体の場合だけ設定する監査ユーザーID。 */
    private Long humanUserId;

    /** 分散処理を追跡する相関ID。 */
    private String correlationId;

    /** 登録処理の冪等キー。 */
    private String idempotencyKey;

    // ---- 業務リンク情報 ----

    /** 紐付け先エンティティ種別（CONTRACT/CUSTOMER/PROJECT等） */
    private String targetType;

    /** 紐付け先エンティティID */
    private Long targetId;
}
