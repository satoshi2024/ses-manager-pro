package com.ses.service.certification;

import lombok.Data;

import java.time.LocalDate;

/**
 * 資格番号の保存期限の判定に使う候補行（#698）。資格番号の値そのものは読まない。
 * 起算日の材料（終端状態になった日・有効期限・退社日・退社案件の完了日）だけを持つ。
 */
@Data
public class CertificationNumberRetentionCandidate {

    private Long id;
    private String tenantId;
    private Long engineerId;
    private String recordState;
    private LocalDate expiresOn;
    private Integer version;
    /** CANCELLED・SUPERSEDED になった日（event の occurred_at。event が無ければ updated_at）。 */
    private LocalDate terminalOn;
    /** t_engineer.resigned_at（#697。退社日。NULL は在籍）。 */
    private LocalDate resignedAt;
    /** 完了した退社案件の完了日（復職・再入社で上書きされた退社は除く）。 */
    private LocalDate resignationCompletedOn;
}
