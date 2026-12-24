package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.ContractDocument;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 契約書ドキュメントMapper。
 * 配送工程の遷移は (id, version, dispatch_state) のCAS（条件付きUPDATE）でのみ行う。
 * MyBatis-Plusの自動SQLは論理削除条件を含むが、手書き@Updateは自前で deleted_flag を付ける。
 */
@Mapper
public interface ContractDocumentMapper extends BaseMapper<ContractDocument> {

    /** 契約・顧客ownershipを満たす書類だけを取得する。tenant不明のlegacy行は不可視。 */
    @Select("SELECT d.* FROM t_contract_document d JOIN t_contract c ON c.id = d.contract_id "
            + "JOIN m_customer mc ON mc.id = c.customer_id "
            + "WHERE d.id = #{id} AND d.deleted_flag = 0 "
            + "AND c.deleted_flag = 0 AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND mc.deleted_flag = 0 AND mc.tenant_id = #{tenantId}")
    ContractDocument selectByIdForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /** tenantごとのdispatch対象を取得する。 */
    @Select("<script>SELECT d.* FROM t_contract_document d JOIN t_contract c ON c.id = d.contract_id "
            + "JOIN m_customer mc ON mc.id = c.customer_id WHERE d.deleted_flag = 0 "
            + "AND c.deleted_flag = 0 AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND mc.deleted_flag = 0 AND mc.tenant_id = #{tenantId} "
            + "AND d.dispatch_state IN "
            + "<foreach collection='states' item='state' open='(' separator=',' close=')'>#{state}</foreach> "
            + "AND (d.next_attempt_at IS NULL OR d.next_attempt_at &lt;= #{now}) "
            + "ORDER BY d.id LIMIT #{limit}</script>")
    List<ContractDocument> selectDispatchDueForTenant(@Param("states") java.util.Collection<String> states,
                                                       @Param("now") LocalDateTime now,
                                                       @Param("limit") int limit,
                                                       @Param("tenantId") String tenantId);

    /** tenantごとのartifact未回収行を取得する。 */
    @Select("SELECT d.* FROM t_contract_document d JOIN t_contract c ON c.id = d.contract_id "
            + "JOIN m_customer mc ON mc.id = c.customer_id WHERE d.deleted_flag = 0 "
            + "AND c.deleted_flag = 0 AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND mc.deleted_flag = 0 AND mc.tenant_id = #{tenantId} "
            + "AND d.dispatch_state = 'COMPLETED' "
            + "AND (d.signed_archive_document_id IS NULL OR d.certificate_archive_document_id IS NULL) "
            + "ORDER BY d.id LIMIT #{limit}")
    List<ContractDocument> selectArtifactPendingForTenant(@Param("limit") int limit,
                                                          @Param("tenantId") String tenantId);

    /** tenantごとのstale claimを取得する。 */
    @Select("SELECT d.* FROM t_contract_document d JOIN t_contract c ON c.id = d.contract_id "
            + "JOIN m_customer mc ON mc.id = c.customer_id WHERE d.deleted_flag = 0 "
            + "AND c.deleted_flag = 0 AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND mc.deleted_flag = 0 AND mc.tenant_id = #{tenantId} "
            + "AND d.dispatch_state IN ('CREATING','UPLOADING','ADDING_PARTICIPANT','SENDING') "
            + "AND d.claimed_at IS NOT NULL AND d.claimed_at < #{threshold} ORDER BY d.id")
    List<ContractDocument> selectStaleClaimsForTenant(@Param("threshold") LocalDateTime threshold,
                                                       @Param("tenantId") String tenantId);

    /**
     * 状態CAS: 期待する(dispatch_state, version)のときだけ新状態へ遷移する。
     *
     * @return 更新行数（0=競合/状態不一致。握り潰さず呼び出し元へ返す）
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, version = version + 1, "
            + "updated_at = NOW() WHERE id = #{id} AND deleted_flag = 0 "
            + "AND dispatch_state = #{from} AND version = #{expectedVersion}")
    int casTransition(@Param("id") Long id,
                      @Param("expectedVersion") int expectedVersion,
                      @Param("from") String from,
                      @Param("to") String to);

    /**
     * worker claim CAS: 未claimかつnext_attempt_at経過済みのQUEUED行だけをclaimする。
     * 同時workerは1件しかclaimできず、claim済み行は他workerから見えない（単一writer保証）。
     * dispatch_attempt_countはretry回数としてretryWait/backoff側で増やす（claimでは増やさない。
     * Round 2 REV-004: version/claim回数をretry上限に使わない）。
     *
     * @return 更新行数（0=他workerがclaim済み/期限前）
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, "
            + "claimed_at = #{claimedAt}, claim_owner = #{owner}, next_attempt_at = NULL, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion} AND claimed_at IS NULL "
            + "AND (next_attempt_at IS NULL OR next_attempt_at <= #{now})")
    int casClaim(@Param("id") Long id,
                 @Param("expectedVersion") int expectedVersion,
                 @Param("from") String from,
                 @Param("to") String to,
                 @Param("claimedAt") LocalDateTime claimedAt,
                 @Param("owner") String owner,
                 @Param("now") LocalDateTime now);

    /**
     * 工程checkpoint CAS: provider呼出し成功後に document/file/participant ID を保存しつつ
     * 次工程へ進める。versionと状態の両方を条件にし、commit順反転やstale workerを排除する。
     *
     * @return 更新行数（0=競合）
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, "
            + "cloudsign_document_id = COALESCE(#{documentId}, cloudsign_document_id), "
            + "cloudsign_file_id = COALESCE(#{fileId}, cloudsign_file_id), "
            + "cloudsign_participant_id = COALESCE(#{participantId}, cloudsign_participant_id), "
            + "cloudsign_status = #{status}, claimed_at = NULL, claim_owner = NULL, "
            + "last_provider_error_code = NULL, version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casCheckpoint(@Param("id") Long id,
                      @Param("expectedVersion") int expectedVersion,
                      @Param("from") String from,
                      @Param("to") String to,
                      @Param("documentId") String documentId,
                      @Param("fileId") String fileId,
                      @Param("participantId") String participantId,
                      @Param("status") Integer status);

    /**
     * 送信queue受付CAS: NONE→QUEUED と同時に operation ID / payload hash を永続化する。
     * 二重クリック・並列request・worker再実行を同じoperationとして扱う（HFP-02-AC-04-01）。
     *
     * @return 更新行数（0=他requestが先にqueue済み/状態不一致）
     */
    @Update("UPDATE t_contract_document SET dispatch_state = 'QUEUED', "
            + "operation_id = #{operationId}, send_payload_sha256 = #{payloadHash}, "
            + "last_provider_error_code = NULL, claimed_at = NULL, claim_owner = NULL, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = 'NONE' "
            + "AND version = #{expectedVersion}")
    int casQueue(@Param("id") Long id,
                 @Param("expectedVersion") int expectedVersion,
                 @Param("operationId") String operationId,
                 @Param("payloadHash") String payloadHash);

    /**
     * 結果不明/恒久エラーへの遷移CAS。error code(PIIなし)を記録し、claimを解放する。
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, "
            + "last_provider_error_code = #{errorCode}, claimed_at = NULL, claim_owner = NULL, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casFail(@Param("id") Long id,
                @Param("expectedVersion") int expectedVersion,
                @Param("from") String from,
                @Param("to") String to,
                @Param("errorCode") String errorCode);

    /**
     * 429等のbounded retry待機CAS: 状態を親工程へ戻し、next_attempt_at を設定して
     * retry回数(dispatch_attempt_count)を増やす。
     * mutationの再実行は429等「受理されなかった」場合だけ（結果不明は自動再実行しない）。
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, "
            + "last_provider_error_code = #{errorCode}, next_attempt_at = #{nextAttemptAt}, "
            + "dispatch_attempt_count = dispatch_attempt_count + 1, "
            + "claimed_at = NULL, claim_owner = NULL, version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casRetryWait(@Param("id") Long id,
                     @Param("expectedVersion") int expectedVersion,
                     @Param("from") String from,
                     @Param("to") String to,
                     @Param("errorCode") String errorCode,
                     @Param("nextAttemptAt") java.time.LocalDateTime nextAttemptAt);

    /**
     * provider GETで確定した状態の保存CAS（polling/manual sync/reconciliation共用）。
     * terminalへの逆戻りはfrom状態CASで排除する。
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, "
            + "cloudsign_status = #{status}, status = #{businessStatus}, "
            + "sent_at = COALESCE(sent_at, #{sentAt}), "
            + "completed_at = CASE WHEN #{to} = 'COMPLETED' THEN COALESCE(completed_at, NOW()) ELSE completed_at END, "
            + "last_synced_at = NOW(), last_provider_error_code = NULL, "
            + "decline_comment = COALESCE(#{declineComment}, decline_comment), "
            + "cancel_kind = COALESCE(#{cancelKind}, cancel_kind), "
            + "claimed_at = NULL, claim_owner = NULL, version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casStatusSync(@Param("id") Long id,
                      @Param("expectedVersion") int expectedVersion,
                      @Param("from") String from,
                      @Param("to") String to,
                      @Param("status") Integer status,
                      @Param("businessStatus") String businessStatus,
                      @Param("sentAt") java.time.LocalDateTime sentAt,
                      @Param("declineComment") String declineComment,
                      @Param("cancelKind") String cancelKind);

    /** 同じ外部書類IDを既に引き継いでいる他行の数（#1181: 二重引き継ぎ防止）。 */
    @Select("SELECT COUNT(*) FROM t_contract_document WHERE deleted_flag = 0 "
            + "AND cloudsign_document_id = #{documentId} AND id <> #{excludeId}")
    int countByCloudsignDocumentId(@Param("documentId") String documentId,
                                   @Param("excludeId") Long excludeId);

    /**
     * 結果不明（CREATE中断で外部ID不明）の手動引き継ぎCAS（#1181）。
     * 外部ID未設定のRECONCILIATION_REQUIRED行にだけ、確認済み外部書類を紐付けて
     * その状態に応じた工程へ進める。解消方法と日時も記録する。
     */
    @Update("UPDATE t_contract_document SET dispatch_state = #{to}, status = #{businessStatus}, "
            + "cloudsign_document_id = #{documentId}, cloudsign_status = #{status}, "
            + "cloudsign_file_id = COALESCE(#{fileId}, cloudsign_file_id), "
            + "cloudsign_participant_id = COALESCE(#{participantId}, cloudsign_participant_id), "
            + "decline_comment = COALESCE(#{declineComment}, decline_comment), "
            + "cancel_kind = COALESCE(#{cancelKind}, cancel_kind), "
            + "sent_at = CASE WHEN #{to} IN ('SENT','COMPLETED','CANCELED') "
            + "THEN COALESCE(sent_at, NOW()) ELSE sent_at END, "
            + "completed_at = CASE WHEN #{to} = 'COMPLETED' THEN COALESCE(completed_at, NOW()) "
            + "ELSE completed_at END, "
            + "last_synced_at = NOW(), last_provider_error_code = NULL, next_attempt_at = NULL, "
            + "claimed_at = NULL, claim_owner = NULL, "
            + "reconciliation_resolution = 'ATTACHED_EXTERNAL_ID', reconciled_at = NOW(), "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 "
            + "AND dispatch_state = 'RECONCILIATION_REQUIRED' "
            + "AND (cloudsign_document_id IS NULL OR cloudsign_document_id = '') "
            + "AND version = #{expectedVersion}")
    int casAttachExternalId(@Param("id") Long id,
                            @Param("expectedVersion") int expectedVersion,
                            @Param("documentId") String documentId,
                            @Param("to") String to,
                            @Param("status") Integer status,
                            @Param("businessStatus") String businessStatus,
                            @Param("declineComment") String declineComment,
                            @Param("cancelKind") String cancelKind,
                            @Param("fileId") String fileId,
                            @Param("participantId") String participantId);

    /**
     * 結果不明の「外部に無かった」確認による送り直しCAS（#1181）。
     * 外部ID未設定の行だけを未送信へ戻し、operation/payloadを破棄して再queue可能にする。
     * 解消方法と日時は再queue後も残す（確認記録）。
     */
    @Update("UPDATE t_contract_document SET dispatch_state = 'NONE', status = '下書き', "
            + "operation_id = NULL, send_payload_sha256 = NULL, dispatch_attempt_count = 0, "
            + "next_attempt_at = NULL, claimed_at = NULL, claim_owner = NULL, "
            + "last_provider_error_code = NULL, "
            + "reconciliation_resolution = 'CONFIRMED_ABSENT_RESEND', reconciled_at = NOW(), "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 "
            + "AND dispatch_state = 'RECONCILIATION_REQUIRED' "
            + "AND (cloudsign_document_id IS NULL OR cloudsign_document_id = '') "
            + "AND version = #{expectedVersion}")
    int casAbandonReconciliation(@Param("id") Long id,
                                 @Param("expectedVersion") int expectedVersion);

    /**
     * 安全側の要確認記録CAS: dispatch状態は維持したまま、provider raw status・業務status・
     * finding code を更新する（未知status/逆戻り疑い。自動送信・自動遷移しない）。
     */
    @Update("UPDATE t_contract_document SET cloudsign_status = #{status}, status = #{businessStatus}, "
            + "last_synced_at = NOW(), last_provider_error_code = #{errorCode}, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casStatusFinding(@Param("id") Long id,
                         @Param("expectedVersion") int expectedVersion,
                         @Param("from") String from,
                         @Param("status") Integer status,
                         @Param("businessStatus") String businessStatus,
                         @Param("errorCode") String errorCode);

    /**
     * GET系のbounded backoff CAS: attemptを増やし、next_attempt_at を設定する（状態は維持）。
     */
    @Update("UPDATE t_contract_document SET last_provider_error_code = #{errorCode}, "
            + "next_attempt_at = #{nextAttemptAt}, dispatch_attempt_count = dispatch_attempt_count + 1, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casGetBackoff(@Param("id") Long id,
                      @Param("expectedVersion") int expectedVersion,
                      @Param("from") String from,
                      @Param("errorCode") String errorCode,
                      @Param("nextAttemptAt") java.time.LocalDateTime nextAttemptAt);

    /**
     * artifact（締結済みPDF/証明書）のarchive IDとhashのCAS保存（HFP-02-AC-07-04/05）。
     * 同一hashの再取得はno-op（呼び出し側が判定）、相違hashは上書きせずfindingのみ。
     */
    @Update("UPDATE t_contract_document SET "
            + "signed_pdf_sha256 = COALESCE(#{signedHash}, signed_pdf_sha256), "
            + "signed_archive_document_id = COALESCE(#{signedArchiveId}, signed_archive_document_id), "
            + "certificate_sha256 = COALESCE(#{certHash}, certificate_sha256), "
            + "certificate_archive_document_id = COALESCE(#{certArchiveId}, certificate_archive_document_id), "
            + "last_provider_error_code = NULL, version = version + 1, updated_at = NOW() "
            + "WHERE id = #{id} AND deleted_flag = 0 AND dispatch_state = #{from} "
            + "AND version = #{expectedVersion}")
    int casArtifactSave(@Param("id") Long id,
                        @Param("expectedVersion") int expectedVersion,
                        @Param("from") String from,
                        @Param("signedHash") String signedHash,
                        @Param("signedArchiveId") Long signedArchiveId,
                        @Param("certHash") String certHash,
                        @Param("certArchiveId") Long certArchiveId);
}
