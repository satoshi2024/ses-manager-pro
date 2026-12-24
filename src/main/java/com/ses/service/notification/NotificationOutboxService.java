package com.ses.service.notification;

import com.ses.entity.Notification;
import com.ses.entity.NotificationOutbox;
import com.ses.mapper.NotificationOutboxMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.List;

/** 通知の外部配信をcommit後に実行し、失敗時は指数backoffで再送する。 */
@Service
@Slf4j
public class NotificationOutboxService {

    private final NotificationOutboxMapper outboxMapper;
    private final NotificationOutboxDispatcher dispatcher;
    /** 即時配達の投入先。無い構成（手動構築の単体テスト等）では定時配達に任せる。 */
    private final java.util.concurrent.Executor dispatchExecutor;

    @Autowired
    public NotificationOutboxService(NotificationOutboxMapper outboxMapper,
                                     NotificationOutboxDispatcher dispatcher,
                                     @Qualifier("notificationOutboxExecutor")
                                     ObjectProvider<java.util.concurrent.Executor> dispatchExecutor) {
        this.outboxMapper = outboxMapper;
        this.dispatcher = dispatcher;
        this.dispatchExecutor = dispatchExecutor == null ? null : dispatchExecutor.getIfAvailable();
    }

    /** 手動構築用。executorが無いため即時配達はせず、定時配達が拾う。 */
    public NotificationOutboxService(NotificationOutboxMapper outboxMapper,
                                     NotificationOutboxDispatcher dispatcher) {
        this(outboxMapper, dispatcher, (java.util.concurrent.Executor) null);
    }

    NotificationOutboxService(NotificationOutboxMapper outboxMapper,
                              NotificationOutboxDispatcher dispatcher,
                              java.util.concurrent.Executor dispatchExecutor) {
        this.outboxMapper = outboxMapper;
        this.dispatcher = dispatcher;
        this.dispatchExecutor = dispatchExecutor;
    }

    /** 通知生成transaction内で外部配信イベントを保存する。 */
    @Transactional(rollbackFor = Exception.class)
    public Long enqueue(Notification notification) {
        if (notification == null || notification.getDedupeKey() == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (notification.getTenantId() == null || notification.getTenantId().isBlank()
                || !tenantId.equals(notification.getTenantId())) {
            throw new IllegalStateException("通知とoutboxのtenantが一致しません");
        }
        NotificationOutbox row = NotificationOutbox.builder()
                .tenantId(tenantId)
                .notificationId(notification.getId())
                .type(notification.getType())
                .title(notification.getTitle())
                .message(notification.getMessage())
                .linkUrl(notification.getLinkUrl())
                .menuKey(notification.getMenuKey())
                .recipientUserId(notification.getRecipientUserId())
                .organizationId(notification.getOrganizationId())
                .dedupeKey(notification.getDedupeKey())
                .status("PENDING")
                .attemptCount(0)
                .nextAttemptAt(now)
                .reconciliationRequired(0)
                .createdAt(now)
                .build();
        try {
            outboxMapper.insert(row);
            return row.getId();
        } catch (DuplicateKeyException e) {
            // 同一通知の再登録は既存outboxへ収束させる。
            return null;
        }
    }

    /** worker側で独立transactionを開始して1件を配信する。定時配達と直接呼出し用。 */
    public boolean dispatchOne(Long outboxId) {
        return dispatcher.dispatchOne(outboxId);
    }

    /**
     * commit直後の即時配達を別threadへ渡す（#1244）。
     *
     * <p>afterCommitの時点では元のtransactionの接続はまだpoolへ返っていない。
     * その場で {@code REQUIRES_NEW} の配達を始めると1操作に接続が2本要り、
     * 同時の操作がpoolの数に達すると全員が2本目を待って詰まる（月末の勤怠提出で
     * 500・無関係な操作まで403になった）。配達は件数を限った専用executor
     * （{@code notificationOutboxExecutor}）へ渡し、request threadはすぐ接続を返す。</p>
     *
     * <p>投入できない時（executor無し・queue満杯・tenant不明）はその場で実行せず、
     * PENDINGのまま定時配達（毎分）に任せる。通知は失われず、最大で約1分遅れる。</p>
     */
    public void dispatchOneAsync(Long outboxId) {
        if (outboxId == null) {
            return;
        }
        if (dispatchExecutor == null) {
            log.debug("通知outboxの即時配達executorが無いため定時配達に任せます: outboxId={}", outboxId);
            return;
        }
        final String tenantId;
        try {
            // worker threadにはtenant文脈が引き継がれないため、投入時に固定する。
            tenantId = AccountingTenantContextHolder.requireTenantContext();
        } catch (RuntimeException e) {
            log.warn("通知outboxの即時配達をtenant不明のため定時配達に任せます: outboxId={}", outboxId);
            return;
        }
        try {
            dispatchExecutor.execute(() -> AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
                try {
                    dispatcher.dispatchOne(outboxId);
                } catch (RuntimeException e) {
                    // 行はPENDING/RETRYのまま残り、定時配達が再試行する。
                    log.warn("通知outboxの即時配達に失敗したため定時配達に任せます: outboxId={} exceptionClass={}",
                            outboxId, e.getClass().getName());
                }
            }));
        } catch (RuntimeException e) {
            // queue満杯等。呼び出し元threadでは実行しない（#1244の詰まりを戻さない）。
            log.warn("通知outboxの即時配達を投入できないため定時配達に任せます: outboxId={} exceptionClass={}",
                    outboxId, e.getClass().getName());
        }
    }

    /** schedulerからdue行をまとめて処理する。各行のclaim・送信・更新は独立transactionで行う。 */
    public int dispatchDue(int requestedLimit) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        try {
            dispatcher.recoverStaleRows();
        } catch (Exception e) {
            // stale recoveryの障害でdue行全体を止めず、次回recoveryへ繰り越す。
            log.error("通知outboxのstale recoveryに失敗しました: exceptionClass={}", e.getClass().getName());
        }
        try {
            dispatcher.reconcilePending();
        } catch (Exception e) {
            // reconciliationの障害で同一batchの新規due行を止めない。
            log.error("通知outboxのreconciliationに失敗しました: exceptionClass={}", e.getClass().getName());
        }
        List<NotificationOutbox> due = outboxMapper.selectDue(tenantId, limit);
        int processed = 0;
        for (NotificationOutbox row : due) {
            try {
                if (dispatcher.dispatchOne(row.getId())) {
                    processed++;
                }
            } catch (Exception e) {
                // 1行の状態障害で同一batchの他行を止めず、対象行はtransaction rollback後に再試行させる。
                log.error("通知outboxの1行処理に失敗しました: outboxId={} exceptionClass={}",
                        row.getId(), e.getClass().getName());
            }
        }
        return processed;
    }
}
