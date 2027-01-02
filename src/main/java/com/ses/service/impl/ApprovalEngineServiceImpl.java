package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalDelegationType;
import com.ses.entity.ApprovalParticipant;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalParticipantMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalNotificationKeys;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteSlot;
import com.ses.service.approval.RouteStepGroup;
import jakarta.annotation.PostConstruct;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 承認engine core（design §3/§6.4）。
 * 対象5業務のadapterはrequest typeごとのaliasをregistryへ登録し、最終承認で既存serviceへ委譲する。
 */
@lombok.extern.slf4j.Slf4j
@Service
public class ApprovalEngineServiceImpl implements ApprovalEngineService {

    private static final String STATUS_REQUESTED = "requested";
    private static final String STATUS_IN_REVIEW = "in_review";
    private static final String STATUS_RETURNED = "returned";
    private static final String STATUS_APPROVED = "approved";
    private static final String STATUS_REJECTED = "rejected";
    private static final String STATUS_WITHDRAWN = "withdrawn";
    private static final String STATUS_CONFLICT = "conflict";

    private final ApprovalRequestMapper approvalRequestMapper;
    private final ApprovalActionMapper approvalActionMapper;
    private final ApprovalDelegationMapper approvalDelegationMapper;
    private final ApprovalDelegationTypeMapper approvalDelegationTypeMapper;
    private final ApprovalParticipantMapper approvalParticipantMapper;
    private final SysUserMapper sysUserMapper;
    private final RouteResolverService routeResolverService;
    private final NotificationService notificationService;
    private final ApprovalNotificationService approvalNotificationService;
    private final ObjectMapper objectMapper;
    private final Map<String, ApprovalTargetAdapter> adaptersByType = new ConcurrentHashMap<>();
    /** ROLE型承認者への組織範囲の適用（#743）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    public ApprovalEngineServiceImpl(ApprovalRequestMapper approvalRequestMapper,
                                      ApprovalActionMapper approvalActionMapper,
                                      ApprovalDelegationMapper approvalDelegationMapper,
                                      ApprovalDelegationTypeMapper approvalDelegationTypeMapper,
                                      ApprovalParticipantMapper approvalParticipantMapper,
                                      SysUserMapper sysUserMapper,
                                      RouteResolverService routeResolverService,
                                      NotificationService notificationService,
                                      ApprovalNotificationService approvalNotificationService,
                                      ObjectMapper objectMapper,
                                      List<ApprovalTargetAdapter> adapters) {
        this.approvalRequestMapper = approvalRequestMapper;
        this.approvalActionMapper = approvalActionMapper;
        this.approvalDelegationMapper = approvalDelegationMapper;
        this.approvalDelegationTypeMapper = approvalDelegationTypeMapper;
        this.approvalParticipantMapper = approvalParticipantMapper;
        this.sysUserMapper = sysUserMapper;
        this.routeResolverService = routeResolverService;
        this.notificationService = notificationService;
        this.approvalNotificationService = approvalNotificationService;
        this.objectMapper = objectMapper;
        adapters.forEach(a -> a.supportedRequestTypes().forEach(type -> this.adaptersByType.put(type, a)));
    }

    @PostConstruct
    void logRegisteredAdapters() {
        // F2で対象adapterが登録されるまでは空のまま（意図的）。ログは出さない。
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRequest request(ApprovalRequestCommand command) {
        String tenantId = requireTenant();
        SysUser applicant = sysUserMapper.selectByIdAndTenant(command.applicantId(), tenantId);
        if (applicant == null) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        if (!Objects.equals(applicant.getStatus(), 1)) {
            // 対象者のアカウント停止中（PR #1785 review 中3）: 安全側に倒し、代行者を申請者へ
            // 差し替えて停止を迂回させない。申請者欄が別人になると承認者にも履歴にも対象者が
            // 残らず、アカウント停止という管理判断を代行で無効化できてしまうため、理由を
            // 明示して拒否する（連携アカウントが無い場合の代行者申請者化とは分ける）。
            if (command.proxyApplicantId() != null
                    && !Objects.equals(command.proxyApplicantId(), command.applicantId())) {
                throw BusinessException.of(403, "error.proxy.applicantSuspended");
            }
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        // 代行申請（#1757）: 代行者も同一tenantの有効な利用者でなければならない（履歴の正本）。
        if (command.proxyApplicantId() != null) {
            SysUser proxy = sysUserMapper.selectByIdAndTenant(command.proxyApplicantId(), tenantId);
            if (proxy == null || !Objects.equals(proxy.getStatus(), 1)) {
                throw BusinessException.of(403, "error.tenant.contextRequired");
            }
        }
        if (command.idempotencyKey() != null) {
            ApprovalRequest existing = approvalRequestMapper.selectByIdempotencyKey(command.idempotencyKey(), tenantId);
            if (existing != null) {
                return existing;
            }
            // 終了状態（競合を含む）の旧行にキーが残っていると insert が一意制約に当たって
            // 500 になり、同じ操作を二度と申請できない（#627）。進行中行が無いことを
            // 確認したうえで、終了状態・削除済み行のキーだけを外してから新規申請を作る。
            approvalRequestMapper.clearTerminalIdempotencyKey(command.idempotencyKey(), tenantId);
        }
        ApprovalTargetAdapter adapter = adaptersByType.get(command.requestType());
        if (adapter != null && adapter.supersedesActiveRequestOnNewVersion(command.requestType())) {
            // 編集のたびに新versionが自動申請される種別（過配賦下書き）は、旧versionの
            // 審査中を理由に編集自体を409にしない。旧申請は新規申請の前にconflictへ寄せる。
            conflictSupersededActiveRequests(tenantId, command);
        } else if (adapter != null) {
            assertNoActiveOperation(tenantId, command.requestType(), command.targetType(),
                    command.targetId(), command.payload(), null);
        }

        ResolvedRoute route;
        try {
            route = routeResolverService.resolve(command.requestType(), command.organizationId(),
                    command.amountSnapshot(), command.applicantId(), LocalDate.now());
        } catch (BusinessException e) {
            try {
                // 設定不足通知は申請transactionと分離し、直後のrollback後も残す(F1 P1)。
                approvalNotificationService.notifyConfigGap(command);
            } catch (RuntimeException ignored) {
                // 元の設定不足エラーを隠さない。通知失敗は運用ログで検知する。
            }
            throw e;
        }

        // 代行者は承認候補から外す（#1757 自己承認禁止）。外した結果、誰も承認できない
        // stepが残る場合は申請時点で止め、承認不能な申請を残さない。
        route = excludeProxyFromRoute(route, command.proxyApplicantId());
        RouteSnapshot snapshot = new RouteSnapshot(route.routeId(), route.versionNo(),
                route.organizationId(), route.steps(), command.organizationId());
        RouteStepGroup firstStep = route.steps().stream()
                .min(Comparator.comparingInt(RouteStepGroup::stepNo))
                .orElseThrow(() -> BusinessException.of("error.approval.approverUnresolved"));

        // 対象行ロックを取る adapter（見積等）は insert 直前に同一transactionで
        // 対象の存在・version を再検証する。snapshot 後に削除・編集された対象へ
        // pending 申請が残る競合を防ぐ（#325 review）。lock順は 対象行 → approval_request
        // insert で、削除側の 対象行 → 承認待ち確認と同順（既存lock順序を崩さない）。
        if (adapter != null && adapter.revalidateVersionOnRequest()
                && !Objects.equals(command.targetVersion(), adapter.currentVersion(command.targetId()))) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        ApprovalRequest entity = ApprovalRequest.builder()
                .tenantId(tenantId)
                .requestType(command.requestType())
                .targetType(command.targetType())
                .targetId(command.targetId())
                .targetVersion(command.targetVersion())
                .applicantId(command.applicantId())
                .proxyApplicantId(command.proxyApplicantId())
                .organizationId(route.organizationId())
                .amountSnapshot(command.amountSnapshot())
                .payloadJson(writeJson(command.payload() == null ? Map.of() : command.payload()))
                .diffJson(command.diff() == null ? null : writeJson(command.diff()))
                .routeSnapshotJson(writeJson(snapshot))
                .status(STATUS_IN_REVIEW)
                .currentStep(firstStep.stepNo())
                .roundNo(1)
                .currentStepStartedAt(LocalDateTime.now())
                .requestedAt(LocalDateTime.now())
                .idempotencyKey(command.idempotencyKey())
                .version(1)
                .build();
        try {
            approvalRequestMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            // 同じ冪等キーの並行申請が先にcommitした。500にせず、その申請を返す
            // （逐次retryで既存申請を返す冪等性の並行版）。読めなければ409で止める。
            if (command.idempotencyKey() != null) {
                ApprovalRequest existing = approvalRequestMapper.selectByIdempotencyKeyForUpdate(
                        command.idempotencyKey(), tenantId);
                if (existing != null) {
                    return existing;
                }
            }
            throw BusinessException.of(409, "error.approval.alreadyRequested");
        }
        entity.setRequestNo("AR-" + entity.getId());
        approvalRequestMapper.update(null, new UpdateWrapper<ApprovalRequest>()
                .eq("id", entity.getId())
                .eq("tenant_id", tenantId)
                .set("request_no", entity.getRequestNo()));
        insertParticipants(entity, snapshot, 1);
        notifyApprovers(entity, firstStep);
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String approve(Long requestId, Long actingUserId, String comment) {
        ApprovalRequest request = lockRequest(requestId);
        requireStatus(request, STATUS_IN_REVIEW);

        RouteSnapshot snapshot = readJson(request.getRouteSnapshotJson(), RouteSnapshot.class);
        RouteStepGroup currentStep = findStep(snapshot, request.getCurrentStep());
        ApproverResolution resolution = authorizeActor(request, snapshot, currentStep, actingUserId, request.getRequestType());
        if (resolution == null) {
            throw BusinessException.of(403, "error.approval.notApprover");
        }

        boolean inserted = insertActionIdempotent(request, currentStep.stepNo(), actingUserId, resolution, "APPROVE", comment);
        if (!inserted) {
            return request.getStatus(); // 同一slotへの二重click/retry。既に記録済みのため何もしない（冪等）。
        }
        // 「承認されました」はここでは出さない（#628）。最終stepで対象が変わっていれば
        // conflictで適用されず、申請者へ成功と未適用の両方が届いてしまう。

        if (!allSlotsSatisfied(request, currentStep)) {
            return STATUS_IN_REVIEW; // 各slotはany-of、stepは全slotが揃うまで進めない
        }

        RouteStepGroup nextStep = findNextStep(snapshot, currentStep.stepNo());
        if (nextStep != null) {
            boolean advanced = casUpdate(request, w -> w
                    .eq("current_step", request.getCurrentStep())
                    .set("current_step", nextStep.stepNo())
                    .set("current_step_started_at", LocalDateTime.now()));
            if (!advanced) {
                throw BusinessException.of("error.common.optimisticLock");
            }
            notifyApprovers(request, nextStep);
            // 中間stepは最終承認と文言を分け、申請者が完了と取り違えないようにする。
            notifyApplicant(request, "APPROVAL_STEP_APPROVED", "承認ステップが進みました",
                    ApprovalNotificationKeys.approved(requestId, roundNo(request), currentStep.stepNo(),
                            resolution.slotOwnerId()));
            return STATUS_IN_REVIEW;
        }

        // 最終step完了。request lock後に対象versionを再検証し、古いsnapshotを適用しない。
        ApprovalTargetAdapter adapter = adaptersByType.get(request.getRequestType());
        if (adapter != null) {
            long currentVersion = adapter.currentVersion(request.getTargetId());
            // versionが合っていても時間経過で適用できない申請（期限切れ見積等）は
            // 同じ conflict で終端させる。適用中の409で審査中に残さない（#634）。
            if (!Objects.equals(request.getTargetVersion(), currentVersion)
                    || adapter.conflictBeforeApply(request)) {
                // 承認・却下・取下げと同じく冪等キーを外す。残すと selectByIdempotencyKey は
                // 競合行を返さないのに insert だけが一意制約に当たり、同内容の再申請が
                // 500 になる（#627）。競合行自体は resubmit で現在値から再申請できる。
                boolean conflicted = casUpdate(request, w -> w
                        .set("status", STATUS_CONFLICT)
                        .set("idempotency_key", null));
                if (!conflicted) {
                    throw BusinessException.of("error.common.optimisticLock");
                }
                request.setStatus(STATUS_CONFLICT);
                request.setIdempotencyKey(null);
                notifyApplicant(request, "APPROVAL_CONFLICT", "承認対象が変更されたため再申請が必要です",
                        ApprovalNotificationKeys.conflict(requestId, roundNo(request), currentStep.stepNo()));
                // 適用されなかったことを承認者へ返し、画面が成功表示にしないようにする（#628）。
                return STATUS_CONFLICT;
            }
        }
        boolean finalized = casUpdate(request, w -> w
                .eq("current_step", request.getCurrentStep())
                .set("status", STATUS_APPROVED)
                .set("finalized_at", LocalDateTime.now())
                .set("idempotency_key", null));
        if (!finalized) {
            throw BusinessException.of("error.common.optimisticLock");
        }
        request.setStatus(STATUS_APPROVED);
        // 承認済み状態を永続化した同一transaction内で対象adapterを適用する。
        // adapter側の失敗時は承認状態と対象更新をまとめてrollbackする。
        if (adapter != null) {
            // #1661: 最終承認者を明示的に渡す（自動仕訳の起票者を申請者で代用させない）。
            adapter.applyApproved(request, actingUserId);
        }
        // 成功通知は適用まで終わってから（#628）。
        notifyApplicant(request, "APPROVAL_APPROVED", "承認申請が承認されました",
                ApprovalNotificationKeys.approved(requestId, roundNo(request), currentStep.stepNo(),
                        resolution.slotOwnerId()));
        return STATUS_APPROVED;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reject(Long requestId, Long actingUserId, String comment) {
        ApprovalRequest request = lockRequest(requestId);
        requireStatus(request, STATUS_IN_REVIEW);

        RouteSnapshot snapshot = readJson(request.getRouteSnapshotJson(), RouteSnapshot.class);
        RouteStepGroup currentStep = findStep(snapshot, request.getCurrentStep());
        ApproverResolution resolution = authorizeActor(request, snapshot, currentStep, actingUserId, request.getRequestType());
        if (resolution == null) {
            throw BusinessException.of(403, "error.approval.notApprover");
        }
        boolean inserted = insertActionIdempotent(request, currentStep.stepNo(), actingUserId, resolution, "REJECT", comment);
        if (!inserted) {
            return;
        }
        notifyApplicant(request, "APPROVAL_REJECTED", "承認申請が却下されました",
                ApprovalNotificationKeys.rejected(requestId, roundNo(request), currentStep.stepNo(),
                        resolution.slotOwnerId()));
        notifySelfServiceApplicant(request, false, comment);
        boolean updated = casUpdate(request, w -> w
                .set("status", STATUS_REJECTED)
                .set("finalized_at", LocalDateTime.now())
                .set("idempotency_key", null));
        if (!updated) {
            throw BusinessException.of("error.common.optimisticLock");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void returnForRevision(Long requestId, Long actingUserId, String comment) {
        // #792: 差戻し理由が無いと申請者は何を直すか分からない。画面だけでなく
        // API・他入口からも空・空白のみのコメントを受け付けない（400）。
        if (comment == null || comment.isBlank()) {
            throw BusinessException.of(400, "error.approval.returnCommentRequired");
        }
        ApprovalRequest request = lockRequest(requestId);
        requireStatus(request, STATUS_IN_REVIEW);

        RouteSnapshot snapshot = readJson(request.getRouteSnapshotJson(), RouteSnapshot.class);
        RouteStepGroup currentStep = findStep(snapshot, request.getCurrentStep());
        ApproverResolution resolution = authorizeActor(request, snapshot, currentStep, actingUserId, request.getRequestType());
        if (resolution == null) {
            throw BusinessException.of(403, "error.approval.notApprover");
        }
        boolean inserted = insertActionIdempotent(request, currentStep.stepNo(), actingUserId, resolution, "RETURN", comment);
        if (!inserted) {
            return;
        }
        notifyApplicant(request, "APPROVAL_RETURNED", "承認申請が差し戻されました",
                ApprovalNotificationKeys.returned(requestId, roundNo(request), currentStep.stepNo(),
                        resolution.slotOwnerId()));
        notifySelfServiceApplicant(request, true, comment);
        boolean updated = casUpdate(request, w -> w.set("status", STATUS_RETURNED));
        if (!updated) {
            throw BusinessException.of("error.common.optimisticLock");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRequest resubmit(Long requestId, Long actingUserId, Map<String, Object> updatedPayload,
                                     Map<String, Object> updatedDiff, BigDecimal updatedAmountSnapshot,
                                     String comment) {
        ApprovalRequest request = lockRequest(requestId);
        if (!STATUS_RETURNED.equals(request.getStatus()) && !STATUS_CONFLICT.equals(request.getStatus())) {
            throw BusinessException.of("error.approval.invalidState");
        }
        // 代行申請（#1757、PR #1785 review 高3）: 申請者本人に加え、この申請の代行者も
        // 再申請できる。第三者は従来どおり403。履歴には操作者（代行者）を残す。
        if (!isApplicantOrProxy(request, actingUserId)) {
            throw BusinessException.of(403, "error.approval.notApprover");
        }

        boolean conflict = STATUS_CONFLICT.equals(request.getStatus());
        Map<String, Object> payload = updatedPayload;
        Map<String, Object> diff = updatedDiff;
        BigDecimal amount = updatedAmountSnapshot;
        Long targetVersion = request.getTargetVersion();
        Long organizationId = request.getOrganizationId();
        ApprovalTargetAdapter adapter = adaptersByType.get(request.getRequestType());
        if (conflict && adapter == null) {
            throw BusinessException.of("error.approval.targetUnsupported");
        }
        // adapterを持つ対象は、クライアントが回送するpayload/diff/金額を一切信用しない
        // （approval.jsは表示用にmask済みの旧snapshotを回送しており、金額の改竄も可能）。
        // 差戻し中に申請者が対象を編集してversionが進んだ場合（見積等）も、旧target_versionの
        // まま再申請すると最終承認で必ずconflictになり、routeも旧金額で解決されてしまう。
        // そのためconflict時だけでなく、returnedでも対象versionがずれている場合と、
        // 対象行ロックで再検証するadapter（revalidateVersionOnRequest）では、
        // 保存済みpayloadをcommandとして現在値からsnapshotを再生成し、最新payload/金額/
        // target_version/組織で完全置換する。versionがずれていない場合は保存済みsnapshotを
        // そのまま使い、snapshot側の状態検証を再申請で新たに失敗させない。
        // lock順は lockRequest（approval_request行）→ adapterの対象行ロックで、
        // 最終承認時の currentVersion 再検証と同順（対象編集側は対象行→承認待ち件数確認のみで
        // approval_request行ロックを取らないため循環しない）。
        boolean refreshedSnapshot = false;
        if (adapter != null) {
            boolean versionDrifted = conflict || adapter.revalidateVersionOnRequest()
                    || !Objects.equals(request.getTargetVersion(), adapter.currentVersion(request.getTargetId()));
            if (versionDrifted) {
                Map<String, Object> command = new java.util.LinkedHashMap<>(
                        readJson(request.getPayloadJson(), new TypeReference<Map<String, Object>>() {}));
                // snapshotが操作種別をcommandから読むadapter（休暇取消等）向けに、
                // 保存済みpayloadに無いrequestTypeを補う。操作自体の差替えは再申請では行わない。
                command.putIfAbsent("requestType", request.getRequestType());
                com.ses.service.approval.ApprovalSnapshot refreshed = adapter.snapshot(request.getTargetId(), command);
                adapter.validateBeforeRequest(refreshed);
                payload = refreshed.payload();
                diff = refreshed.diff();
                amount = refreshed.amountSnapshot();
                targetVersion = refreshed.targetVersion();
                if (refreshed.organizationId() != null) {
                    organizationId = refreshed.organizationId();
                }
                refreshedSnapshot = true;
            } else {
                payload = readJson(request.getPayloadJson(), new TypeReference<Map<String, Object>>() {});
                diff = request.getDiffJson() == null ? null
                        : readJson(request.getDiffJson(), new TypeReference<Map<String, Object>>() {});
                amount = request.getAmountSnapshot();
            }
        }

        if (adapter != null) {
            // 競合・差戻しの後に同じ操作の新規申請が審査中なら、旧申請の再申請で
            // 審査中を2件にしない（#627）。新規申請側と同じ検査を共有する。
            assertNoActiveOperation(request.getTenantId(), request.getRequestType(),
                    request.getTargetType(), request.getTargetId(), payload, request.getId());
        }

        // 金額変更で帯を跨いだ場合に旧routeの承認者で高額を承認させない。
        // 再申請roundでは金額帯に合わせてrouteを再解決し、snapshotを書き換える。
        BigDecimal amountForRoute = amount != null ? amount : request.getAmountSnapshot();
        // 再申請でも代行者は承認候補へ戻さない（#1757）。route解決の申請者は操作者（代行者）
        // ではなく申請行の申請者（対象者）で固定する。代行者で解決すると
        // APPLICANT_MANAGER等が代行者の所属で引かれてしまう（PR #1785 review 高3）。
        ResolvedRoute resolved = excludeProxyFromRoute(routeResolverService.resolve(
                request.getRequestType(), organizationId,
                amountForRoute, request.getApplicantId(), LocalDate.now()), request.getProxyApplicantId());
        RouteSnapshot snapshot = new RouteSnapshot(resolved.routeId(), resolved.versionNo(),
                resolved.organizationId(), resolved.steps(), organizationId);
        RouteStepGroup firstStep = snapshot.steps().stream()
                .min(Comparator.comparingInt(RouteStepGroup::stepNo))
                .orElseThrow(() -> BusinessException.of("error.approval.approverUnresolved"));

        // #793: 再申請も承認・差戻し・取下げと同じく履歴へ残す。roundは差戻しを受けた
        // 現在roundに付ける（新roundの先頭stepへ申請者本人のactionを置くと、同一roundの
        // 取下げ履歴と一意制約で衝突して取下げ行が落ちるため）。CAS失敗時は同一
        // transactionのrollbackでこの行も消える。空白だけのコメントは未入力として扱う。
        // 履歴の操作者は実際に再申請した人（代行時は代行者）にする（PR #1785 review 高3）。
        insertActionIdempotent(request, firstStep.stepNo(), actingUserId,
                new ApproverResolution(actingUserId, false, 0), "RESUBMIT",
                comment == null || comment.isBlank() ? null : comment);

        int nextRound = roundNo(request) + 1;
        final Map<String, Object> finalPayload = payload;
        final Map<String, Object> finalDiff = diff;
        final BigDecimal finalAmount = amount;
        final Long finalTargetVersion = targetVersion;
        final Long finalOrganizationId = resolved.organizationId();
        final boolean replaceSnapshot = refreshedSnapshot;
        final String routeSnapshotJson = writeJson(snapshot);
        boolean updated = casUpdate(request, w -> {
            w.set("status", STATUS_IN_REVIEW)
                    .set("current_step", firstStep.stepNo())
                    .set("round_no", nextRound)
                    .set("current_step_started_at", LocalDateTime.now())
                    .set("requested_at", LocalDateTime.now())
                    .set("route_snapshot_json", routeSnapshotJson);
            if (replaceSnapshot) {
                // adapterが現在値から再生成したsnapshotを完全置換する（conflict・差戻し後編集とも）。
                // 金額なし業務ではnullも意味のある値なので、条件付きsetで旧値を残さない。
                w.set("payload_json", writeJson(finalPayload == null ? Map.of() : finalPayload))
                        .set("diff_json", finalDiff == null ? null : writeJson(finalDiff))
                        .set("amount_snapshot", finalAmount)
                        .set("target_version", finalTargetVersion)
                        .set("organization_id", finalOrganizationId);
            } else {
                if (finalPayload != null) {
                    w.set("payload_json", writeJson(finalPayload));
                }
                if (finalDiff != null) {
                    w.set("diff_json", writeJson(finalDiff));
                }
                if (finalAmount != null) {
                    w.set("amount_snapshot", finalAmount);
                }
            }
            return w;
        });
        if (!updated) {
            throw BusinessException.of("error.common.optimisticLock");
        }

        approvalParticipantMapper.deleteByRequestId(request.getId());
        insertParticipants(request, snapshot, nextRound);
        request.setStatus(STATUS_IN_REVIEW);
        request.setCurrentStep(firstStep.stepNo());
        request.setRoundNo(nextRound);
        request.setCurrentStepStartedAt(LocalDateTime.now());
        request.setRouteSnapshotJson(routeSnapshotJson);
        if (replaceSnapshot) {
            request.setTargetVersion(finalTargetVersion);
            request.setOrganizationId(finalOrganizationId);
            request.setPayloadJson(writeJson(finalPayload == null ? Map.of() : finalPayload));
            request.setDiffJson(finalDiff == null ? null : writeJson(finalDiff));
            request.setAmountSnapshot(finalAmount);
        } else {
            if (finalPayload != null) request.setPayloadJson(writeJson(finalPayload));
            if (finalDiff != null) request.setDiffJson(writeJson(finalDiff));
            if (finalAmount != null) request.setAmountSnapshot(finalAmount);
        }
        notifyApprovers(request, firstStep);
        return request;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void withdraw(Long requestId, Long actingUserId, String comment) {
        ApprovalRequest request = lockRequest(requestId);
        // 代行申請（#1757、PR #1785 review 高3）: 申請者本人に加え、この申請の代行者も
        // 取り下げられる。第三者は従来どおり403。
        if (!isApplicantOrProxy(request, actingUserId)) {
            throw BusinessException.of(403, "error.approval.notApprover");
        }
        if (isTerminal(request.getStatus())) {
            throw BusinessException.of("error.approval.invalidState");
        }
        // 承認/却下/差戻しと同様に履歴へ記録する（#326）。操作者は実際に取り下げた人
        // （代行時は代行者）。自己承認禁止のため同一round/stepに申請者・代行者の
        // actionが既にあることはない。
        insertActionIdempotent(request, request.getCurrentStep(), actingUserId,
                new ApproverResolution(actingUserId, false, 0), "WITHDRAW", comment);
        boolean updated = casUpdate(request, w -> w
                .set("status", STATUS_WITHDRAWN)
                .set("finalized_at", LocalDateTime.now())
                .set("idempotency_key", null));
        if (!updated) {
            throw BusinessException.of("error.common.optimisticLock");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void withdrawForDeletedTarget(String targetType, Long targetId, Long actingUserId) {
        for (ApprovalRequest request : approvalRequestMapper.selectOpenByTargetForUpdate(
                requireTenant(), targetType, targetId)) {
            if (actingUserId != null) {
                insertActionIdempotent(request, request.getCurrentStep(), actingUserId,
                        new ApproverResolution(actingUserId, false, 0), "WITHDRAW",
                        com.ses.common.util.MessageUtils.getMessage("approval.withdraw.targetDeleted"));
            }
            boolean updated = casUpdate(request, w -> w
                    .set("status", STATUS_WITHDRAWN)
                    .set("finalized_at", LocalDateTime.now())
                    .set("idempotency_key", null));
            if (!updated) {
                throw BusinessException.of("error.common.optimisticLock");
            }
        }
    }

    // ------------------------------------------------------------
    // internal helpers
    // ------------------------------------------------------------

    /** 取下げ・再申請の操作者が申請者本人か、この申請の代行者本人か（#1757）。 */
    private boolean isApplicantOrProxy(ApprovalRequest request, Long actingUserId) {
        return actingUserId != null
                && (Objects.equals(request.getApplicantId(), actingUserId)
                || Objects.equals(request.getProxyApplicantId(), actingUserId));
    }

    /** 代行申請の代行者をrouteの承認候補から外す（#1757）。候補が空になるstepは申請時点で拒否する。 */
    private ResolvedRoute excludeProxyFromRoute(ResolvedRoute route, Long proxyApplicantId) {
        if (route == null || proxyApplicantId == null) {
            return route;
        }
        List<RouteStepGroup> steps = route.steps().stream().map(step -> {
            List<RouteSlot> slots = step.slots().stream().map(slot -> new RouteSlot(
                    slot.slotIndex(), slot.approverType(),
                    slot.candidateUserIds().stream()
                            .filter(candidate -> !Objects.equals(candidate, proxyApplicantId)).toList(),
                    slot.requiredCount())).toList();
            if (slots.stream().anyMatch(slot -> slot.candidateUserIds().isEmpty())) {
                throw BusinessException.of("error.approval.approverUnresolved");
            }
            List<Long> approverIds = slots.stream()
                    .flatMap(slot -> slot.candidateUserIds().stream()).distinct().toList();
            return new RouteStepGroup(step.stepNo(), step.slaHours(), approverIds, slots);
        }).toList();
        return new ResolvedRoute(route.routeId(), route.versionNo(), route.organizationId(), steps);
    }

    private ApprovalRequest lockRequest(Long id) {
        ApprovalRequest request = approvalRequestMapper.selectByIdForUpdate(id);
        if (request == null) {
            throw BusinessException.of(404, "error.approval.notFound");
        }
        return request;
    }

    private void requireStatus(ApprovalRequest request, String expected) {
        if (!expected.equals(request.getStatus())) {
            throw BusinessException.of("error.approval.invalidState");
        }
    }

    private boolean isTerminal(String status) {
        return STATUS_APPROVED.equals(status) || STATUS_REJECTED.equals(status)
                || STATUS_WITHDRAWN.equals(status) || STATUS_CONFLICT.equals(status);
    }

    private RouteStepGroup findStep(RouteSnapshot snapshot, int stepNo) {
        return snapshot.steps().stream().filter(s -> s.stepNo() == stepNo).findFirst()
                .orElseThrow(() -> BusinessException.of("error.approval.invalidState"));
    }

    private RouteStepGroup findNextStep(RouteSnapshot snapshot, int currentStepNo) {
        return snapshot.steps().stream()
                .filter(s -> s.stepNo() > currentStepNo)
                .min(Comparator.comparingInt(RouteStepGroup::stepNo))
                .orElse(null);
    }

    /** 解決済みslot(代理時は委任元)。design §6.4の「先着1件を有効」判定に使う。 */
    private record ApproverResolution(Long slotOwnerId, boolean delegated, int slotIndex) {
    }

    private int roundNo(ApprovalRequest request) {
        return request.getRoundNo() == null ? 1 : request.getRoundNo();
    }

    /**
     * 職務分離済みのstep候補に対し、本人一致または承認操作時点で有効な代理を認可する。
     * 同一人物が複数slotの候補になっている場合は、snapshot順で最初の未充足slotだけを解決する。
     */
    private ApproverResolution authorizeActor(ApprovalRequest request, RouteSnapshot snapshot,
                                              RouteStepGroup step,
                                              Long actingUserId, String requestType) {
        // 職務分離(R1.4): 申請者本人の承認は、slot所有者一致・代理経由を含め常に禁止する。
        // 代理作成時の from==to チェックだけでは to=申請者 の経路を止められない。
        if (Objects.equals(actingUserId, request.getApplicantId())
                || Objects.equals(actingUserId, request.getProxyApplicantId())) {
            // 代行申請（#1757）では代行者も申請者と同列に扱い、代理経由・管理者回退を含め禁止する。
            throw BusinessException.of(403, "error.approval.selfApproveForbidden");
        }

        List<ApprovalAction> actions = approvalActionMapper.selectList(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getTenantId, request.getTenantId())
                .eq(ApprovalAction::getRequestId, request.getId())
                .eq(ApprovalAction::getRoundNo, roundNo(request))
                .eq(ApprovalAction::getStepNo, step.stepNo()));

        ApprovalAction previousByActor = actions.stream()
                .filter(a -> Objects.equals(a.getApproverUserId(), actingUserId))
                .findFirst().orElse(null);
        if (previousByActor != null) {
            return new ApproverResolution(previousByActor.getApproverSlotUserId(),
                    previousByActor.getDelegatedFrom() != null,
                    previousByActor.getSlotIndex() == null ? 0 : previousByActor.getSlotIndex());
        }

        LocalDate today = LocalDate.now();
        Map<Long, Boolean> scopeBySlotOwner = new java.util.HashMap<>();
        for (RouteSlot slot : step.slots()) {
            for (Long slotOwner : slot.candidateUserIds()) {
                if (slotOwner == null) {
                    continue;
                }
                // #743: ROLE型承認者には組織範囲を掛ける。修正前から審査中の申請でも、
                // 別組織のマネージャーは承認・却下・差戻しできない。判定は操作者ではなく
                // slot所有者（代理時は委任元）の範囲で行う（#743 review）: 範囲内の
                // マネージャーが別組織の者へ委任すれば代理でき、範囲外のマネージャーが
                // 全社範囲者へ委任しても承認できない。明示指定（USER等）は従来どおり。
                if ("ROLE".equals(slot.approverType())
                        && !scopeBySlotOwner.computeIfAbsent(slotOwner, owner ->
                                withinOrganizationScope(request, snapshot, owner, today))) {
                    continue;
                }
                ApprovalAction occupied = actions.stream()
                        .filter(a -> Objects.equals(a.getApproverSlotUserId(), slotOwner))
                        .findFirst().orElse(null);
                if (occupied != null) {
                    // 本人が代理actionの後に再送した場合も同一slotの冪等retryとして扱う。
                    if (Objects.equals(slotOwner, actingUserId)) {
                        return new ApproverResolution(slotOwner, occupied.getDelegatedFrom() != null,
                                occupied.getSlotIndex() == null ? slot.slotIndex() : occupied.getSlotIndex());
                    }
                    boolean delegatedRetry = approvalDelegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                    .eq(ApprovalDelegation::getFromUserId, slotOwner)
                                    .eq(ApprovalDelegation::getTenantId, request.getTenantId())
                                    .eq(ApprovalDelegation::getToUserId, actingUserId)
                                    .le(ApprovalDelegation::getValidFrom, today)
                                    .and(w -> w.isNull(ApprovalDelegation::getValidTo).or()
                                            .ge(ApprovalDelegation::getValidTo, today)))
                            .stream()
                            .anyMatch(d -> requestTypeAllowed(d, requestType));
                    if (delegatedRetry) {
                        return new ApproverResolution(slotOwner, true, slot.slotIndex());
                    }
                    continue;
                }
                if (Objects.equals(slotOwner, actingUserId)) {
                    return new ApproverResolution(slotOwner, false, slot.slotIndex());
                }
                boolean delegated = approvalDelegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                        .eq(ApprovalDelegation::getFromUserId, slotOwner)
                                .eq(ApprovalDelegation::getTenantId, request.getTenantId())
                                .eq(ApprovalDelegation::getToUserId, actingUserId)
                                .le(ApprovalDelegation::getValidFrom, today)
                                .and(w -> w.isNull(ApprovalDelegation::getValidTo).or()
                                        .ge(ApprovalDelegation::getValidTo, today)))
                        .stream()
                        .anyMatch(d -> requestTypeAllowed(d, requestType));
                if (delegated) {
                    return new ApproverResolution(slotOwner, true, slot.slotIndex());
                }
            }
        }
        return adminFallbackResolution(request, snapshot, step, actions, actingUserId, today,
                scopeBySlotOwner);
    }

    /**
     * 修正前から審査中の申請で、ROLE型slotの候補が全員組織範囲外（または候補なし）の
     * 場合の管理者回退（#743 review）。新規申請は経路解決時に管理者候補へ回退するが、
     * 既存snapshotは書き換えられないため、誰も承認できない申請を残さないよう
     * 管理者本人に限ってそのslotを充足させる。範囲内の候補がいるslotでは使えない。
     * slot所有者は管理者本人として記録する（存在しない委任を履歴に作らない）。
     */
    private ApproverResolution adminFallbackResolution(ApprovalRequest request, RouteSnapshot snapshot,
                                                       RouteStepGroup step,
                                                       List<ApprovalAction> actions,
                                                       Long actingUserId, LocalDate today,
                                                       Map<Long, Boolean> scopeBySlotOwner) {
        if (organizationScopeService == null) {
            return null;
        }
        SysUser actor = sysUserMapper.selectByIdAndTenant(actingUserId, request.getTenantId());
        if (actor == null || !Objects.equals(actor.getStatus(), 1)
                || !"管理者".equals(actor.getRole())) {
            return null;
        }
        // 範囲外の候補から委任を受けた管理者は回退を使えない。委任経由では委任元の
        // 範囲で判定され承認できない、という#743 reviewの効果を回退で崩さないため。
        // 委任を受けていない別の管理者は回退で承認できる。
        boolean delegatedFromCandidate = step.slots().stream()
                .flatMap(slot -> slot.candidateUserIds().stream())
                .filter(Objects::nonNull)
                .distinct()
                .anyMatch(candidate -> approvalDelegationMapper.selectList(
                                new LambdaQueryWrapper<ApprovalDelegation>()
                                        .eq(ApprovalDelegation::getFromUserId, candidate)
                                        .eq(ApprovalDelegation::getTenantId, request.getTenantId())
                                        .eq(ApprovalDelegation::getToUserId, actingUserId)
                                        .le(ApprovalDelegation::getValidFrom, today)
                                        .and(w -> w.isNull(ApprovalDelegation::getValidTo)
                                                .or().ge(ApprovalDelegation::getValidTo, today)))
                        .stream()
                        .anyMatch(d -> requestTypeAllowed(d, request.getRequestType())));
        if (delegatedFromCandidate) {
            return null;
        }
        for (RouteSlot slot : step.slots()) {
            if (!"ROLE".equals(slot.approverType())) {
                continue;
            }
            long approvedCount = actions.stream()
                    .filter(a -> "APPROVE".equals(a.getAction()))
                    .filter(a -> (a.getSlotIndex() == null ? 0 : a.getSlotIndex()) == slot.slotIndex())
                    .filter(a -> slot.candidateUserIds().contains(a.getApproverSlotUserId())
                            || Objects.equals(a.getApproverSlotUserId(), a.getApproverUserId()))
                    .map(ApprovalAction::getApproverSlotUserId)
                    .distinct().count();
            if (approvedCount >= slot.requiredCount()) {
                continue;
            }
            boolean hasInScopeCandidate = slot.candidateUserIds().stream()
                    .filter(Objects::nonNull)
                    .filter(candidate -> !Objects.equals(candidate, request.getApplicantId()))
                    .anyMatch(candidate -> scopeBySlotOwner.computeIfAbsent(candidate, owner ->
                            withinOrganizationScope(request, snapshot, owner, today)));
            if (!hasInScopeCandidate) {
                return new ApproverResolution(actingUserId, false, slot.slotIndex());
            }
        }
        return null;
    }

    /**
     * slot所有者（代理時は委任元）の組織範囲内か（#743 review）。
     * 経路解決時の絞り込み（RouteResolverServiceImpl）と同じ規則: 申請者が所有者の
     * 直属か、対象組織が所有者の許可組織に入るか。対象組織がsnapshotにも申請行にも
     * 無い申請（組織なし申請）は申請者の所属で判定する。
     * 所有者のロールがマネージャー以外（管理者・一般ロール・範囲無効時）は全社範囲。
     * 所有者が引けない場合はマネージャーとして扱いfail-closedに倒す。
     */
    private boolean withinOrganizationScope(ApprovalRequest request, RouteSnapshot snapshot,
                                            Long slotOwnerId, LocalDate today) {
        if (organizationScopeService == null) {
            return true;
        }
        SysUser slotOwner = sysUserMapper.selectByIdAndTenant(slotOwnerId, request.getTenantId());
        String slotOwnerRole = slotOwner == null || slotOwner.getRole() == null
                ? "マネージャー" : slotOwner.getRole();
        if (organizationScopeService.hasFullAccessFor(slotOwnerRole)) {
            return true;
        }
        // #787: 一覧・詳細（ApprovalViewServiceImpl）と同じく、snapshotに対象組織が無い
        // 既存申請は申請行のorganization_id（対象組織として定義された列）で判定する。
        // ここを揃えないと、見えるのに承認・差戻しだけできない申請が残る。
        Long targetOrganizationId = snapshot == null ? null : snapshot.targetOrganizationId();
        if (targetOrganizationId == null) {
            targetOrganizationId = request.getOrganizationId();
        }
        if (targetOrganizationId == null) {
            return organizationScopeService.isAllowedUserFor(
                    slotOwnerId, slotOwnerRole, request.getApplicantId(), today);
        }
        return organizationScopeService.allowedDirectUserIdsFor(slotOwnerId, slotOwnerRole, today)
                        .contains(request.getApplicantId())
                || organizationScopeService.allowedOrganizationIdsFor(slotOwnerId, slotOwnerRole, today)
                        .contains(targetOrganizationId);
    }

    /** 子表を正本とする。子行0件は全種別対象。request_types_jsonは参照しない。 */
    private boolean requestTypeAllowed(ApprovalDelegation delegation, String requestType) {
        List<String> types = approvalDelegationTypeMapper.selectRequestTypes(delegation.getId(),
                delegation.getTenantId());
        return types == null || types.isEmpty() || types.contains(requestType);
    }

    private boolean insertActionIdempotent(ApprovalRequest request, int stepNo, Long actingUserId,
                                            ApproverResolution resolution, String action, String comment) {
        ApprovalAction row = ApprovalAction.builder()
                .tenantId(request.getTenantId())
                .requestId(request.getId())
                .roundNo(roundNo(request))
                .stepNo(stepNo)
                .slotIndex(resolution.slotIndex())
                .approverUserId(actingUserId)
                .approverSlotUserId(resolution.slotOwnerId())
                .action(action)
                .comment(comment)
                .delegatedFrom(resolution.delegated() ? resolution.slotOwnerId() : null)
                .actedAt(LocalDateTime.now())
                .build();
        try {
            approvalActionMapper.insert(row);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** 各slotのrequiredCountを満たした場合だけstep成立とする。現行requiredCountは1。 */
    private boolean allSlotsSatisfied(ApprovalRequest request, RouteStepGroup step) {
        List<ApprovalAction> approvals = approvalActionMapper.selectList(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getTenantId, request.getTenantId())
                .eq(ApprovalAction::getRequestId, request.getId())
                .eq(ApprovalAction::getRoundNo, roundNo(request))
                .eq(ApprovalAction::getStepNo, step.stepNo())
                .eq(ApprovalAction::getAction, "APPROVE"));
        return !step.slots().isEmpty() && step.slots().stream().allMatch(slot -> {
            long count = approvals.stream()
                    .filter(a -> (a.getSlotIndex() == null ? 0 : a.getSlotIndex()) == slot.slotIndex())
                    // 管理者回退（#743 review）は候補外の管理者本人がslot所有者として記録される。
                    // actionはauthorizeActorを通ったものだけが入るため、本人一致はその回退だけを指す。
                    .filter(a -> slot.candidateUserIds().contains(a.getApproverSlotUserId())
                            || Objects.equals(a.getApproverSlotUserId(), a.getApproverUserId()))
                    .map(ApprovalAction::getApproverSlotUserId)
                    .distinct().count();
            return count >= slot.requiredCount();
        });
    }

    /** 申請時点の現在roundの申請者・全slot候補をSQL可視性用participantへ保存する。 */
    private void insertParticipants(ApprovalRequest request, RouteSnapshot snapshot, int round) {
        approvalParticipantMapper.insert(ApprovalParticipant.builder()
                .tenantId(request.getTenantId())
                .requestId(request.getId()).userId(request.getApplicantId())
                .participantRole("applicant").roundNo(round).build());
        // 代行者も参加者として残し、一覧・詳細で自分の代行申請を見られるようにする（#1757）。
        if (request.getProxyApplicantId() != null
                && !Objects.equals(request.getProxyApplicantId(), request.getApplicantId())) {
            approvalParticipantMapper.insert(ApprovalParticipant.builder()
                    .tenantId(request.getTenantId())
                    .requestId(request.getId()).userId(request.getProxyApplicantId())
                    .participantRole("proxy").roundNo(round).build());
        }
        snapshot.steps().stream()
                .flatMap(step -> step.slots().stream())
                .flatMap(slot -> slot.candidateUserIds().stream())
                .filter(Objects::nonNull)
                .distinct()
                .forEach(userId -> approvalParticipantMapper.insert(ApprovalParticipant.builder()
                        .tenantId(request.getTenantId())
                        .requestId(request.getId()).userId(userId)
                        .participantRole("approver").roundNo(round).build()));
    }

    /** status/current_step/versionの複合CASでUPDATEする（design §6.4）。呼出前にlockRequest済みであること。 */
    private boolean casUpdate(ApprovalRequest request,
                               java.util.function.UnaryOperator<UpdateWrapper<ApprovalRequest>> customize) {
        UpdateWrapper<ApprovalRequest> wrapper = new UpdateWrapper<ApprovalRequest>()
                .eq("id", request.getId())
                .eq("tenant_id", request.getTenantId())
                .eq("status", request.getStatus())
                .eq("current_step", request.getCurrentStep())
                .eq("version", request.getVersion() == null ? 1 : request.getVersion());
        wrapper = customize.apply(wrapper);
        int currentVersion = request.getVersion() == null ? 1 : request.getVersion();
        wrapper.set("version", currentVersion + 1);
        return approvalRequestMapper.update(null, wrapper) > 0;
    }

    private void notifyApprovers(ApprovalRequest request, RouteStepGroup step) {
        if (step.approverUserIds() == null || step.approverUserIds().isEmpty()) {
            // #853同型: 宛先未指定で静かに破棄しない（route解決の異常を検知できるようにする）。
            log.warn("[承認通知] 承認者が解決できていないため申請通知を作成しません: requestId={} stepNo={}",
                    request.getId(), step.stepNo());
            return;
        }
        String message = writeJson(List.of("notification.msg.APPROVAL_REQUESTED",
                request.getRequestNo(), request.getRequestType()));
        String dedupeKey = ApprovalNotificationKeys.requested(request.getId(), roundNo(request), step.stepNo());
        for (Long approverId : step.approverUserIds()) {
            notificationService.publishToUser(approverId, "APPROVAL_REQUESTED", "承認申請が届きました", message,
                    NotificationLinks.approvalToHandle(request.getId()), dedupeKey, "approval");
        }
    }

    private void notifyApplicant(ApprovalRequest request, String type, String title, String dedupeKey) {
        // 社内の利用者が自分で出した休暇・経費（#1757）。却下・差戻しは理由つきの本人向け通知だけにする。
        boolean staffSelfRequest = isStaffSelfRequest(request);
        if (staffSelfRequest && ("APPROVAL_REJECTED".equals(type) || "APPROVAL_RETURNED".equals(type))) {
            return;
        }
        String messageKey = switch (type) {
            case "APPROVAL_RETURNED" -> "notification.msg.APPROVAL_RETURNED.withType";
            case "APPROVAL_REJECTED" -> "notification.msg.APPROVAL_REJECTED.withType";
            case "APPROVAL_CONFLICT" -> "notification.msg.APPROVAL_CONFLICT.withType";
            case "APPROVAL_STEP_APPROVED" -> "notification.msg.APPROVAL_STEP_APPROVED.withType";
            default -> "notification.msg.APPROVAL_APPROVED.withType";
        };
        // #537: 申請番号だけでは何の通知か分からない。申請種別コードを付け、表示時に
        // 閲覧者の言語の表示名へ写す（NotificationServiceImpl。保存時はコードのまま）。
        String message = writeJson(List.of(messageKey, request.getRequestNo(), request.getCurrentStep(),
                request.getRequestType() == null ? "" : request.getRequestType()));
        // #1225: 要員の申請者には承認画面（menu=approval・リンク先403）ではなく本人の画面で出す。
        // 却下・差戻しは本人向け別通知（LEAVE_REJECTED等）があるため、ここでは従来どおりにし
        // 二重表示を避ける。承認・段階承認・競合は本人向け別通知が無いのでこの通知自体を寄せる。
        String linkUrl = NotificationLinks.approvalRequest(request.getId());
        String menuKey = "approval";
        if (("APPROVAL_APPROVED".equals(type) || "APPROVAL_STEP_APPROVED".equals(type)
                || "APPROVAL_CONFLICT".equals(type)) && (isEngineerApplicant(request) || staffSelfRequest)) {
            switch (request.getRequestType() == null ? "" : request.getRequestType()) {
                case "leave.request", "leave.cancel" -> {
                    linkUrl = NotificationLinks.myLeave(request.getTargetId());
                    menuKey = "myLeave";
                }
                case "expense.request" -> {
                    linkUrl = NotificationLinks.myExpense(request.getTargetId());
                    menuKey = "myExpenses";
                }
                case "profile.change", "skill.change", "career.change" -> {
                    linkUrl = NotificationLinks.MY_PROFILE;
                    menuKey = "myProfile";
                }
                default -> {
                    // 要員が申請できる種別以外でも、開けない承認画面へは送らない。
                    linkUrl = NotificationLinks.MY_DASHBOARD;
                    menuKey = "myDashboard";
                }
            }
        }
        notificationService.publishToUser(request.getApplicantId(), type, title, message,
                linkUrl, dedupeKey, menuKey);
    }

    /** 申請者が要員ロールか。解決できない時は従来どおり承認画面宛にする。 */
    private boolean isEngineerApplicant(ApprovalRequest request) {
        SysUser applicant = applicantOf(request);
        return applicant != null && "要員".equals(applicant.getRole());
    }

    /** 営業・HR・マネージャーが自分で出した休暇・経費の申請か（代行は従来どおり承認画面宛）。 */
    private boolean isStaffSelfRequest(ApprovalRequest request) {
        if (request.getProxyApplicantId() != null || request.getRequestType() == null
                || !java.util.Set.of("leave.request", "leave.cancel", "expense.request").contains(request.getRequestType())) {
            return false;
        }
        SysUser applicant = applicantOf(request);
        return applicant != null
                && com.ses.service.selfservice.StaffEmployeeRecordService.isStaff(applicant.getRole());
    }

    private SysUser applicantOf(ApprovalRequest request) {
        if (request.getApplicantId() == null || sysUserMapper == null) {
            return null;
        }
        return request.getTenantId() == null
                ? sysUserMapper.selectById(request.getApplicantId())
                : sysUserMapper.selectByIdAndTenant(request.getApplicantId(), request.getTenantId());
    }

    /**
     * 経費・休暇・変更申請の却下・差戻しは、理由（コメント）入りの本人向け通知も発行する
     * （#734 / #1152）。approval engineのAPPROVAL_*通知はmenuKey=approvalで要員には
     * 不可視（リンク先の承認画面も403）のため、本人が持つメニュー
     * （myExpenses / myLeave / myProfile）へ紐付けて別途出す。
     */
    private void notifySelfServiceApplicant(ApprovalRequest request, boolean returned, String comment) {
        String type;
        String title;
        String linkUrl;
        String menuKey;
        switch (request.getRequestType() == null ? "" : request.getRequestType()) {
            case "expense.request" -> {
                type = returned ? "EXPENSE_RETURNED" : "EXPENSE_REJECTED";
                title = returned ? "経費申請が差し戻されました" : "経費申請が却下されました";
                linkUrl = NotificationLinks.myExpense(request.getTargetId());
                menuKey = "myExpenses";
            }
            case "leave.request", "leave.cancel" -> {
                type = returned ? "LEAVE_RETURNED" : "LEAVE_REJECTED";
                title = returned ? "休暇申請が差し戻されました" : "休暇申請が却下されました";
                linkUrl = NotificationLinks.myLeave(request.getTargetId());
                menuKey = "myLeave";
            }
            case "profile.change", "skill.change", "career.change" -> {
                type = returned ? "CHANGE_REQUEST_RETURNED" : "CHANGE_REQUEST_REJECTED";
                title = returned ? "変更申請が差し戻されました" : "変更申請が却下されました";
                linkUrl = NotificationLinks.MY_PROFILE;
                menuKey = "myProfile";
            }
            default -> {
                return;
            }
        }
        String reason = comment == null || comment.isBlank() ? "-" : comment.trim();
        // 却下・差戻し理由に長さ制限は無く、JSON全体が t_notification.message
        // VARCHAR(500) に入る。長い理由をそのまま載せるとstrict modeのinsert失敗で
        // reject/returnForRevision のtransactionごとrollbackしてしまうため、通知には
        // 抜粋だけを載せる（全文は承認履歴のcomment＝本人画面のapprovalCommentに残る）。
        // 引号・改行等のJSON escapeで膨らむ分も含め、全体が500字以内に収まるまで
        // 抜粋を縮める。切断はcode point単位で行い、代理対を割らない。
        String message;
        int reasonLimit = 200;
        while (true) {
            message = writeJson(List.of("notification.msg." + type, request.getRequestNo(),
                    truncateCodePoints(reason, reasonLimit)));
            if (message.length() <= 500 || reasonLimit == 0) {
                break;
            }
            reasonLimit /= 2;
        }
        notificationService.publishToUser(request.getApplicantId(), type, title, message, linkUrl,
                "self-service-" + type.toLowerCase(java.util.Locale.ROOT) + ":" + request.getId()
                        + ":" + roundNo(request) + ":" + request.getCurrentStep(),
                menuKey);
    }

    /** code point単位で最大 {@code maxCodePoints} 字に切り、切った場合は末尾に「…」を付ける。 */
    private static String truncateCodePoints(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints)) + "…";
    }

    /**
     * 同じ業務操作の審査中申請が既にあれば409で拒否する（#627）。新規申請と
     * 競合・差戻しからの再申請の両方で呼び、どちらを先にしても審査中が2件に
     * ならないようにする。操作の単位は種別・対象で、単価改定の適用開始月と
     * 対象行の無い月次締めの対象月だけは別の操作として区別する。
     *
     * <p>操作単位の行ロックは無いため、異なる冪等キーの真の並行申請までは
     * 直列化できない（対象行ロックを取るadapterでは申請作成同士は直列化される）。
     * 同じ冪等キーの並行申請は一意制約と再読取りで1件に寄せる。</p>
     */
    private void assertNoActiveOperation(String tenantId, String requestType, String targetType,
                                         Long targetId, Map<String, Object> payload, Long excludeId) {
        List<ApprovalRequest> active = approvalRequestMapper.selectActiveByOperation(
                tenantId, requestType, targetType, targetId);
        if (!sameOperation(active, targetId, payload, excludeId).isEmpty()) {
            throw BusinessException.of(409, "error.approval.alreadyRequested");
        }
    }

    /**
     * 新versionの申請が旧versionの審査中申請を置き換える種別
     * （{@link ApprovalTargetAdapter#supersedesActiveRequestOnNewVersion(String)}）で、
     * 新規申請の前に同じ操作の審査中をconflictへ寄せる。旧snapshotは最終承認でも
     * version不一致でconflictになるため、その終端を前倒しするだけで、申請者本人の
     * 操作である取下げ（WITHDRAW履歴）には偽らない。冪等キーも最終承認時のconflictと
     * 同じく外す。
     *
     * <p>寄せるのはtarget versionが厳密に古い行だけ。同version（冪等キーの違う二重申請）・
     * より新しいversion（古いsnapshotからの申請）・version不明の審査中が1件でもあれば、
     * 何も書かずに従来どおり409で止める。行はFOR UPDATEの現在読取りでid順にロックし、
     * 並行する承認・取下げと直列化する。route解決やinsertが後段で失敗すれば同じ
     * transactionごとrollbackされ、旧申請だけが終端した状態にはならない。再申請
     * （resubmit）はこの経路を通らず、審査中があれば409のままなので、conflict化した
     * 旧申請を新しい審査中と並べて復活させることはできない。</p>
     */
    private void conflictSupersededActiveRequests(String tenantId, ApprovalRequestCommand command) {
        List<ApprovalRequest> active = approvalRequestMapper.selectActiveByOperationForUpdate(
                tenantId, command.requestType(), command.targetType(), command.targetId());
        List<ApprovalRequest> superseded = sameOperation(active, command.targetId(), command.payload(), null);
        if (superseded.isEmpty()) {
            return;
        }
        if (command.targetVersion() == null || superseded.stream().anyMatch(other ->
                other.getTargetVersion() == null || other.getTargetVersion() >= command.targetVersion())) {
            throw BusinessException.of(409, "error.approval.alreadyRequested");
        }
        for (ApprovalRequest other : superseded) {
            boolean conflicted = casUpdate(other, w -> w
                    .set("status", STATUS_CONFLICT)
                    .set("idempotency_key", null));
            if (!conflicted) {
                throw BusinessException.of("error.common.optimisticLock");
            }
            other.setStatus(STATUS_CONFLICT);
            other.setIdempotencyKey(null);
            // 編集者本人には新しい申請が自動で作られるため通知しない。旧申請者が別人なら、
            // 最終承認時のconflictと同じ通知で対象が変わったことを知らせる。
            if (!Objects.equals(other.getApplicantId(), command.applicantId())) {
                notifyApplicant(other, "APPROVAL_CONFLICT", "承認対象が変更されたため再申請が必要です",
                        ApprovalNotificationKeys.conflict(other.getId(), roundNo(other),
                                other.getCurrentStep()));
            }
        }
    }

    /** 審査中行のうち、区別子まで含めて同じ業務操作に当たるもの。区別子が読めない行は同じ操作として安全側に倒す。 */
    private List<ApprovalRequest> sameOperation(List<ApprovalRequest> active, Long targetId,
                                                Map<String, Object> payload, Long excludeId) {
        if (active == null || active.isEmpty()) {
            return List.of();
        }
        String discriminator = operationDiscriminator(targetId, payload);
        return active.stream()
                .filter(other -> !Objects.equals(other.getId(), excludeId))
                .filter(other -> {
                    String otherDiscriminator = operationDiscriminator(targetId, readPayloadOrNull(other));
                    return discriminator == null || otherDiscriminator == null
                            || discriminator.equals(otherDiscriminator);
                })
                .toList();
    }

    private String operationDiscriminator(Long targetId, Map<String, Object> payload) {
        String applyFromMonth = ApprovalPayloads.displayText(payload, "applyFromMonth");
        if (!applyFromMonth.isEmpty()) {
            return "applyFromMonth:" + applyFromMonth;
        }
        if (targetId == null) {
            String month = ApprovalPayloads.displayText(payload, "month");
            if (!month.isEmpty()) {
                return "month:" + month;
            }
        }
        return null;
    }

    private Map<String, Object> readPayloadOrNull(ApprovalRequest request) {
        try {
            return request.getPayloadJson() == null ? null
                    : readJson(request.getPayloadJson(), new TypeReference<Map<String, Object>>() {});
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String requireTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("承認申請のJSONシリアライズに失敗しました", e);
        }
    }

    private <T> T readJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("承認申請のJSONデシリアライズに失敗しました", e);
        }
    }

    private <T> T readJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("承認申請のJSONデシリアライズに失敗しました", e);
        }
    }
}
