package com.ses.featureenablement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.FeatureEnablementRequest;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementRequestMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 証拠の類の署名の延長の申請（{@code SIGN_OFF_EXTENSION}）の一覧・承認・却下・取下げ・期限切れ（feature-enablement-console design §6.5）。
 *
 * <p>機能を開く操作と設定の変更は申請を使わない（ENT-FE-C1。requirements §2 の D-11・D-14）。申請の表を使うのは署名の延長だけで、署名を
 * 要する開放単位（NF05・NF06・NF07）が残る間だけ使い、署名の基盤と一緒に消す。延長は表の CHECK（申請者と承認者は別人）と延長の記録の
 * 複合 FK に依るため、申請者本人の承認・却下は従来どおり拒む。</p>
 */
@Service
public class FeatureSignOffExtensionService {

    /** 申請の期限（J-07。7日）。 */
    public static final Duration REQUEST_TTL = Duration.ofDays(7);
    static final int LIST_LIMIT = 100;

    private final FeatureEnablementWriteSupport write;
    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureEnablementRequestMapper requestMapper;
    private final FeatureEnablementProperties properties;
    private final FeatureSignOffExtensionApprover approver;
    private final FeatureEnablementTenant tenant;

    public FeatureSignOffExtensionService(FeatureEnablementWriteSupport write, FeatureEnablementActorPolicy actorPolicy,
                                          FeatureEnablementRequestMapper requestMapper,
                                          FeatureEnablementProperties properties,
                                          FeatureSignOffExtensionApprover approver, FeatureEnablementTenant tenant) {
        this.write = write;
        this.actorPolicy = actorPolicy;
        this.requestMapper = requestMapper;
        this.properties = properties;
        this.approver = approver;
        this.tenant = tenant;
    }

    /** 延長の申請（新しい順。{@value #LIST_LIMIT} 件まで）。 */
    public List<FeatureEnablementRequest> list(FeatureEnablementActor actor) {
        if (actor == null) {
            throw BusinessException.of(403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        }
        return requestMapper.selectList(new LambdaQueryWrapper<FeatureEnablementRequest>()
                .eq(FeatureEnablementRequest::getTenantId, tenant.tenantId())
                .eq(FeatureEnablementRequest::getRequestType, FeatureSignOffService.REQUEST_TYPE_EXTENSION)
                .orderByDesc(FeatureEnablementRequest::getId).last("LIMIT " + LIST_LIMIT));
    }

    /** 承認する（申請者以外。STALE・EXPIRED・条件の不成立は commit してから結果の値で返す）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public FeatureEnablementApprovalResult approve(long requestId, int expectedVersion, String reason,
                                                   FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        if (properties == null || !properties.isAllowed()) {
            throw BusinessException.of(409, "error.featureEnablement.masterClosed");
        }
        String reasonText = optionalText(reason);
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        FeatureEnablementRequest request = lockPendingRequest(context, requestId, expectedVersion);
        if (checked.userId().equals(request.getRequestedBy())) {
            throw BusinessException.of(403, "error.featureEnablement.selfDecision");
        }
        FeatureEnablementApprovalResult result;
        if (!request.getExpiresAt().isAfter(context.now())) {
            write.endBySystem(context, request, "EXPIRED", "FEATURE_OPEN_EXPIRED", "REQUEST_EXPIRED");
            result = new FeatureEnablementApprovalResult(FeatureEnablementApprovalResult.Outcome.EXPIRED, requestId,
                    List.of());
        } else {
            result = approver.approveLocked(context, request, checked, reasonText);
        }
        write.finish(context);
        return result;
    }

    /** 却下する（申請者以外。理由が必須）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void reject(long requestId, int expectedVersion, String reason, FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        String reasonText = FeatureEnablementServiceImpl.requiredReason(reason);
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        FeatureEnablementRequest request = lockPendingRequest(context, requestId, expectedVersion);
        if (checked.userId().equals(request.getRequestedBy())) {
            throw BusinessException.of(403, "error.featureEnablement.selfDecision");
        }
        decide(context, request, "REJECTED", checked, reasonText, "FEATURE_OPEN_REJECTED");
        write.finish(context);
        write.notifier().notifyUser(request.getRequestedBy(), "extensionRejected", new Object[0],
                "FEATURE_ENABLEMENT:REJECTED:" + request.getTargetKey() + ":" + request.getId());
    }

    /** 取り下げる（申請者だけ）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void withdraw(long requestId, int expectedVersion, FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        FeatureEnablementRequest request = lockPendingRequest(context, requestId, expectedVersion);
        if (!checked.userId().equals(request.getRequestedBy())) {
            throw BusinessException.of(403, "error.featureEnablement.withdrawOnlyRequester");
        }
        decide(context, request, "WITHDRAWN", checked, null, "FEATURE_OPEN_WITHDRAWN");
        write.finish(context);
    }

    /**
     * 期限を過ぎた未決の申請を EXPIRED にする（日の始まりの処理）。終えた件数。種類を絞らない: 申請を作るのは延長だけだが、旧い版で
     * 作られて残った開放・設定の変更の申請もここで終える。
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public int expirePendingRequests() {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.scheduler());
        int expired = write.expirePending(context, null);
        write.finish(context);
        return expired;
    }

    // ---------------------------------------------------------------- helper

    /** 未決の延長の申請を lock して読む（他の種類の申請は扱わない）。 */
    private FeatureEnablementRequest lockPendingRequest(FeatureEnablementWriteSupport.WriteContext context, long requestId,
                                                        int expectedVersion) {
        FeatureEnablementRequest found = requestMapper.selectById(requestId);
        if (found == null || !context.tenantId().equals(found.getTenantId())) {
            throw BusinessException.of(404, "error.featureEnablement.requestNotFound");
        }
        if (!FeatureSignOffService.REQUEST_TYPE_EXTENSION.equals(found.getRequestType())) {
            throw BusinessException.of(409, "error.featureEnablement.requestTypeUnsupported");
        }
        FeatureEnablementRequest request = requestMapper.selectByIdForUpdate(requestId);
        if (request == null || !"PENDING".equals(request.getStatus())) {
            throw BusinessException.of(409, "error.featureEnablement.requestNotPending");
        }
        if (!Objects.equals(request.getVersion(), expectedVersion)) {
            throw BusinessException.of(409, "error.featureEnablement.requestVersionMismatch");
        }
        return request;
    }

    private void decide(FeatureEnablementWriteSupport.WriteContext context, FeatureEnablementRequest request, String status,
                        FeatureEnablementActor actor, String reasonText, String auditCode) {
        UpdateWrapper<FeatureEnablementRequest> update = new UpdateWrapper<>();
        update.eq("id", request.getId()).eq("status", "PENDING").eq("version", request.getVersion())
                .set("status", status).set("decided_by", actor.userId()).set("decided_at", context.now())
                .set("decision_reason", reasonText).set("version", request.getVersion() + 1);
        if (requestMapper.update(null, update) != 1) {
            throw BusinessException.of(409, "error.featureEnablement.concurrentChange");
        }
        write.event(context, "REQUEST", request.getTargetKey(), request.getId(), status, "PENDING", status, null, null);
        write.audit(context, auditCode, request.getId(), "{\"request\":" + request.getId() + ",\"status\":\"PENDING\"}",
                "{\"request\":" + request.getId() + ",\"status\":\"" + status + "\"}");
        context.markChanged(null);
    }

    private static String optionalText(String text) {
        return text == null || text.isBlank() ? null : FeatureEnablementServiceImpl.requiredReason(text);
    }
}
