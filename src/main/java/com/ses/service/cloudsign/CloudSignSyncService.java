package com.ses.service.cloudsign;

import com.ses.common.enums.CloudSignErrorCode;
import com.ses.common.enums.DispatchState;
import com.ses.common.exception.BusinessException;
import com.ses.config.CloudSignProperties;
import com.ses.dto.cloudsign.CloudSignDocument;
import com.ses.entity.ContractDocument;
import com.ses.mapper.ContractDocumentMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 送信後状態の同期（HFP-02-05）。poll schedulerとmanual syncの両方が同じservice/mappingを使い、
 * provider GETはtransaction外、保存はversion CASで行う（HFP-02-AC-06-01/02）。
 * terminal状態からの逆戻り・締結後再送・意図しないreminderを拒否する。
 */
@Slf4j
@Service
public class CloudSignSyncService {

    /**
     * poll対象: 送信済み(SENT)のみ。
     * RECONCILIATION_REQUIREDはdesign §6.2の3条件（一意特定＋原本/recipient一致＋reviewer監査）を
     * 満たす専用操作（manual sync）だけで復旧する。pollが自動遷移してはならない（HFP-02-AC-04-05）。
     */
    private static final Set<String> POLL_STATES = Set.of(
            DispatchState.SENT.name());

    private static final Set<String> TERMINAL_STATES = Set.of(
            DispatchState.COMPLETED.name(),
            DispatchState.CANCELED.name(),
            DispatchState.FAILED_FINAL.name());

    private final ContractDocumentMapper mapper;
    private final CloudSignApiClient api;
    private final CloudSignRateLimiter rateLimiter;
    private final CloudSignProperties properties;
    private final CloudSignStatusMapper statusMapper;
    private final CloudSignMonitor monitor;
    private final TransactionTemplate transactionTemplate;

    public CloudSignSyncService(ContractDocumentMapper mapper,
                                CloudSignApiClient api,
                                CloudSignRateLimiter rateLimiter,
                                CloudSignProperties properties,
                                CloudSignStatusMapper statusMapper,
                                CloudSignMonitor monitor,
                                TransactionTemplate transactionTemplate) {
        this.mapper = mapper;
        this.api = api;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.statusMapper = statusMapper;
        this.monitor = monitor;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 一件の状態をprovider GETで同期する（manual sync / poll共用）。
     * terminal行・外部ID未設定行はGETせずそのまま（逆戻り・不要呼出し防止）。
     */
    public void syncDocument(Long id) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 未設定のまま正常終了すると、manual syncがHTTP 200で「同期しました」と偽成功表示になる（#416）。
        // pollはpollDue側でenabled=falseを0件として扱うため、ここでは例外で明示する。
        if (!properties.isEnabled()) {
            throw BusinessException.of("error.contract.document.cloudsignNotConfigured");
        }
        ContractDocument doc = mapper.selectByIdForTenant(id, tenantId);
        if (doc == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        String state = doc.getDispatchState();
        if (TERMINAL_STATES.contains(state)) {
            // terminal逆戻り禁止（HFP-02-AC-05-03）。同期対象でないことも成功として見せない。
            throw BusinessException.of("error.contract.document.invalidState");
        }
        String documentId = doc.getCloudsignDocumentId();
        if (documentId == null || documentId.isBlank()) {
            // 未送信/送信前は同期対象外。何も同期していないのに成功表示にしない（#416）。
            throw BusinessException.of("error.contract.document.invalidState");
        }
        rateLimiter.acquire();
        CloudSignDocument remote;
        try {
            remote = api.getDocument(documentId);
        } catch (CloudSignApiException e) {
            monitor.recordError(e.getCode());
            handleGetFailure(doc, e);
            return;
        }
        applyRemote(doc, remote);
    }

    /** poll対象のactive行を古い順にbatchで同期する。一行の失敗でbatch全体を止めない。 */
    public int pollDue(int limit) {
        return pollDue(limit, AccountingTenantContextHolder.requireTenantContext());
    }

    /** inventory runnerからtenantを明示して呼び出すpoll本体。 */
    public int pollDue(int limit, String tenantId) {
        if (tenantId == null || tenantId.isBlank()
                || !tenantId.equals(AccountingTenantContextHolder.requireTenantContext())) {
            throw new IllegalStateException("契約書pollのtenant contextが不正です");
        }
        if (!properties.isEnabled()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        java.util.List<ContractDocument> due = mapper.selectDispatchDueForTenant(POLL_STATES, now,
                Math.max(1, limit), tenantId);
        int processed = 0;
        for (ContractDocument doc : due) {
            try {
                syncDocument(doc.getId());
                processed++;
            } catch (RuntimeException e) {
                log.warn("[契約書sync] 一行の同期失敗をbatch全体へ波及させない: docId={} error={}",
                        doc.getId(), safeError(e));
            }
        }
        return processed;
    }

    /**
     * 結果不明（CREATE中断で外部ID不明）の手動引き継ぎ（#1181）。
     * 運用者がCloudSign側で確認した書類IDを受け取り、GETで同一書類であることを
     * 照合（作成時noteのoperation marker、無ければ宛先/件名）してから紐付ける。
     * 下書きなら配送工程を再開し、送信済み以降ならその状態へ同期する。
     */
    public void reconcileAttach(Long id, String externalDocumentId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (!properties.isEnabled()) {
            throw BusinessException.of("error.contract.document.cloudsignNotConfigured");
        }
        String documentId = externalDocumentId == null ? "" : externalDocumentId.trim();
        if (documentId.isEmpty() || documentId.length() > 100
                || !documentId.matches("[A-Za-z0-9_-]+")) {
            throw BusinessException.of("error.contract.document.reconcileInvalidId");
        }
        ContractDocument doc = requireReconciliationWithoutExternalId(id, tenantId);
        if (mapper.countByCloudsignDocumentId(documentId, id) > 0) {
            throw BusinessException.of("error.contract.document.reconcileExternalAlreadyUsed");
        }
        rateLimiter.acquire();
        CloudSignDocument remote;
        try {
            remote = api.getDocument(documentId);
        } catch (CloudSignApiException e) {
            monitor.recordError(e.getCode());
            if (e.getCode() == CloudSignErrorCode.NOT_FOUND) {
                throw BusinessException.of("error.contract.document.reconcileExternalNotFound");
            }
            throw BusinessException.of("error.contract.document.reconcileExternalCheckFailed",
                    e.getCode().name());
        }
        if (remote == null || !documentId.equals(remote.id()) || !isSameOperation(doc, remote)) {
            throw BusinessException.of("error.contract.document.reconcileExternalMismatch");
        }
        Integer status = remote.status();
        // 既にupload/宛先追加まで進んでいる書類は、そのfile/participantを引き継いで
        // 二重upload・二重宛先追加をしない（#1181）。
        String fileId = remote.files() != null && !remote.files().isEmpty()
                ? remote.files().get(0).id() : null;
        String participantId = remote.participants() == null ? null : remote.participants().stream()
                .filter(pt -> doc.getRecipientEmail() != null
                        && doc.getRecipientEmail().equalsIgnoreCase(pt.email()))
                .map(com.ses.dto.cloudsign.CloudSignParticipant::id)
                .findFirst().orElse(null);
        String to;
        String business;
        if (status != null && status == 0) {
            to = fileId != null && participantId != null
                    ? DispatchState.READY_TO_SEND.name()
                    : fileId != null ? DispatchState.FILE_UPLOADED.name()
                    : DispatchState.DOCUMENT_CREATED.name();
            business = "下書き";
        } else if (status != null && status == 1) {
            to = DispatchState.SENT.name();
            business = "先方確認中";
        } else if (status != null && status == 2) {
            to = DispatchState.COMPLETED.name();
            business = "締結済";
        } else if (status != null && status == 3) {
            to = DispatchState.CANCELED.name();
            business = "取消・却下";
        } else {
            throw BusinessException.of("error.contract.document.reconcileUnsupportedStatus");
        }
        String declineComment = status == 3 ? statusMapper.declineCommentOf(remote) : null;
        String cancelKind = status == 3 ? statusMapper.cancelKindOf(remote) : null;
        Integer updated = transactionTemplate.execute(tx -> mapper.casAttachExternalId(
                doc.getId(), safeVersion(doc), documentId, to, status, business,
                declineComment, cancelKind, fileId, participantId));
        if (updated == null || updated != 1) {
            throw BusinessException.of("error.contract.document.invalidState");
        }
        log.info("[契約書reconciliation] 外部書類を引き継ぎ: docId={} state={} status={}",
                doc.getId(), to, status);
    }

    /**
     * 結果不明の「外部に無かった」確認による送り直し（#1181）。
     * 外部ID未設定の行だけを未送信へ戻す。確認表明（confirmedAbsent）が無い場合は拒否する。
     * ローカル操作のみのため、連携停止中でも記録できる（再queueは連携有効時のみ）。
     */
    public void reconcileAbandon(Long id, boolean confirmedAbsent) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (!confirmedAbsent) {
            throw BusinessException.of("error.contract.document.reconcileConfirmRequired");
        }
        ContractDocument doc = requireReconciliationWithoutExternalId(id, tenantId);
        Integer updated = transactionTemplate.execute(tx -> mapper.casAbandonReconciliation(
                doc.getId(), safeVersion(doc)));
        if (updated == null || updated != 1) {
            throw BusinessException.of("error.contract.document.invalidState");
        }
        log.info("[契約書reconciliation] 外部に無いことを確認し送り直し可能へ: docId={}", doc.getId());
    }

    private ContractDocument requireReconciliationWithoutExternalId(Long id, String tenantId) {
        ContractDocument doc = mapper.selectByIdForTenant(id, tenantId);
        if (doc == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!DispatchState.RECONCILIATION_REQUIRED.name().equals(doc.getDispatchState())
                || (doc.getCloudsignDocumentId() != null && !doc.getCloudsignDocumentId().isBlank())) {
            throw BusinessException.of("error.contract.document.invalidState");
        }
        return doc;
    }

    /**
     * 引き継ぎ先がこの送信操作の書類か照合する（#1181）。
     * 第一候補は作成時に付けたnoteのoperation marker。noteが返らない場合は、
     * 宛先メール一致、または下書きで宛先・ファイル未登録かつ件名に契約IDを含む
     * （旧件名）ことまでを許容し、それ以外は誤引き継ぎとして拒否する。
     */
    private static boolean isSameOperation(ContractDocument doc, CloudSignDocument remote) {
        if (remote.note() != null && !remote.note().isBlank()) {
            return doc.getOperationId() != null
                    && remote.note().contains("op:" + doc.getOperationId());
        }
        if (remote.participants() != null && doc.getRecipientEmail() != null
                && remote.participants().stream()
                        .anyMatch(pt -> doc.getRecipientEmail().equalsIgnoreCase(pt.email()))) {
            return true;
        }
        boolean emptyDraft = remote.status() != null && remote.status() == 0
                && (remote.participants() == null || remote.participants().isEmpty())
                && (remote.files() == null || remote.files().isEmpty());
        return emptyDraft && remote.title() != null && doc.getContractId() != null
                && remote.title().contains(String.valueOf(doc.getContractId()));
    }

    private void applyRemote(ContractDocument doc, CloudSignDocument remote) {
        Integer status = remote.status();
        if (status == null) {
            recordFinding(doc, "POLL_NO_STATUS");
            return;
        }
        String business = statusMapper.businessStatus(status);
        if (DispatchState.RECONCILIATION_REQUIRED.name().equals(doc.getDispatchState())) {
            // 専用操作（manual sync）: 同一外部書類の一意特定＋原本/recipient一致を証明できた場合のみ復旧。
            // 一致を証明できない場合は状態を維持し、誤宛先書類を締結済へ確定しない（REV-002）。
            if (remoteStatusIsTerminal(status) && remoteMatchesSent(doc, remote)) {
                syncTo(doc, terminalStateOf(status), status, business, remote);
            } else {
                recordFinding(doc, "VERIFY_MISMATCH:" + status);
            }
            return;
        }
        switch (status) {
            case 1 -> syncTo(doc, DispatchState.SENT.name(), 1, business, remote);
            case 2 -> syncTo(doc, DispatchState.COMPLETED.name(), 2, business, remote);
            case 3 -> syncTo(doc, DispatchState.CANCELED.name(), 3, business, remote);
            case 4 -> recordFinding(doc, "POLL_TEMPLATE");
            case 0 -> recordFinding(doc, "POLL_REVERSAL_DRAFT");
            default -> {
                monitor.recordUnknownStatus();
                recordFinding(doc, "POLL_UNKNOWN_STATUS:" + status);
            }
        }
    }

    private static boolean remoteStatusIsTerminal(Integer status) {
        return status != null && (status == 1 || status == 2 || status == 3);
    }

    private static String terminalStateOf(Integer status) {
        return switch (status) {
            case 2 -> DispatchState.COMPLETED.name();
            case 3 -> DispatchState.CANCELED.name();
            default -> DispatchState.SENT.name();
        };
    }

    /**
     * 送信時file IDと宛先（email）がremoteに存在することを証明する。
     * これが揃わない限り「同一外部書類を一件に特定・原本/recipient一致」とはみなさない。
     */
    private static boolean remoteMatchesSent(ContractDocument doc, CloudSignDocument remote) {
        if (doc.getCloudsignFileId() == null || doc.getCloudsignFileId().isBlank()) {
            return false;
        }
        if (!remote.hasFileId(doc.getCloudsignFileId())) {
            return false;
        }
        if (doc.getRecipientEmail() == null || doc.getRecipientEmail().isBlank()) {
            return false;
        }
        return remote.participants() != null && remote.participants().stream()
                .anyMatch(p -> doc.getRecipientEmail().equalsIgnoreCase(p.email()));
    }

    private void syncTo(ContractDocument doc, String to, Integer providerStatus, String businessStatus,
                        CloudSignDocument remote) {
        // status=3では却下理由と取消・却下の区分も保存する（#1182）。それ以外はnullで既存値を保持。
        String declineComment = providerStatus != null && providerStatus == 3
                ? statusMapper.declineCommentOf(remote) : null;
        String cancelKind = providerStatus != null && providerStatus == 3
                ? statusMapper.cancelKindOf(remote) : null;
        Integer updated = transactionTemplate.execute(status -> mapper.casStatusSync(
                doc.getId(), safeVersion(doc), doc.getDispatchState(), to,
                providerStatus, businessStatus, LocalDateTime.now(), declineComment, cancelKind));
        if (updated != null && updated == 1) {
            log.info("[契約書sync] 状態同期: docId={} {}→{} status={}",
                    doc.getId(), doc.getDispatchState(), to, providerStatus);
        } else {
            // manual syncとpollのcommit順反転: 既に他方が確定済み。CASで逆戻りしない。
            log.warn("[契約書sync] CAS競合で状態を維持（逆戻りなし）: docId={} from={} version={}",
                    doc.getId(), doc.getDispatchState(), safeVersion(doc));
        }
    }

    /** 安全側の要確認遷移: dispatch状態は維持し、status/error codeだけ更新する。 */
    private void recordFinding(ContractDocument doc, String code) {
        Integer updated = transactionTemplate.execute(status -> mapper.casStatusFinding(
                doc.getId(), safeVersion(doc), doc.getDispatchState(),
                doc.getCloudsignStatus(), "要確認", code));
        if (updated != null && updated == 1) {
            log.warn("[契約書sync] 未知/逆戻り状態を要確認に記録: docId={} code={}", doc.getId(), code);
        }
    }

    /** GET失敗（5xx/timeout/429）: bounded backoff。4xx確定はFAILED_FINAL。 */
    private void handleGetFailure(ContractDocument doc, CloudSignApiException e) {
        String state = doc.getDispatchState();
        if (e.getCode() == CloudSignErrorCode.RATE_LIMITED) {
            backoff(doc, state, "RATE_LIMITED", 60);
            return;
        }
        if (e.getCode() == CloudSignErrorCode.SERVER_ERROR
                || e.getCode() == CloudSignErrorCode.TIMEOUT
                || e.getCode() == CloudSignErrorCode.NETWORK) {
            int attempts = safeAttempts(doc);
            if (attempts >= Math.max(1, properties.getMaxAttempts())) {
                failFinal(doc, state, "GET_ATTEMPT_LIMIT:" + e.getCode().name());
            } else {
                backoff(doc, state, "GET:" + e.getCode().name(), 60);
            }
            return;
        }
        if (e.getCode() == CloudSignErrorCode.UNAUTHORIZED
                || e.getCode() == CloudSignErrorCode.INVALID_CLIENT) {
            monitor.recordError(CloudSignErrorCode.UNAUTHORIZED);
            failFinal(doc, state, "CREDENTIAL_FAILURE");
            return;
        }
        // 4xx等の確定失敗: 再試行しない
        failFinal(doc, state, e.getCode().name());
    }

    private void backoff(ContractDocument doc, String state, String code, long minutes) {
        Integer updated = transactionTemplate.execute(status -> mapper.casGetBackoff(
                doc.getId(), safeVersion(doc), state, code,
                LocalDateTime.now().plusMinutes(minutes)));
        if (updated != null && updated == 1) {
            log.warn("[契約書sync] GET backoff設定: docId={} code={} next={}分後", doc.getId(), code, minutes);
        }
    }

    private void failFinal(ContractDocument doc, String state, String code) {
        Integer updated = transactionTemplate.execute(status -> mapper.casFail(
                doc.getId(), safeVersion(doc), state,
                DispatchState.FAILED_FINAL.name(), code));
        if (updated != null && updated == 1) {
            log.warn("[契約書sync] 恒久エラー: docId={} code={}", doc.getId(), code);
        }
    }

    private static int safeVersion(ContractDocument doc) {
        return doc.getVersion() == null ? 0 : doc.getVersion();
    }

    private static int safeAttempts(ContractDocument doc) {
        return doc.getDispatchAttemptCount() == null ? 0 : doc.getDispatchAttemptCount();
    }

    private static String safeError(Throwable t) {
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }
}
