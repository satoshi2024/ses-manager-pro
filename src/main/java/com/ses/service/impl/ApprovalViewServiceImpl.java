package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.approval.ApprovalActionView;
import com.ses.dto.approval.ApprovalDiffItem;
import com.ses.dto.approval.ApprovalRequestListItem;
import com.ses.dto.approval.ApprovalRequestListResponse;
import com.ses.dto.approval.ApprovalRequestView;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.common.util.PageUtils;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalTargetLabelResolver;
import com.ses.service.approval.ApprovalViewService;
import com.ses.service.approval.RouteSlot;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
@Service
public class ApprovalViewServiceImpl implements ApprovalViewService {

    private static final Set<String> TERMINAL = Set.of("approved", "rejected", "withdrawn", "conflict");
    private final ApprovalRequestMapper requestMapper;
    private final ApprovalActionMapper actionMapper;
    private final ApprovalDelegationMapper delegationMapper;
    private final ObjectMapper objectMapper;
    private final AuthorizationService authorizationService;
    private final ApprovalDelegationTypeMapper delegationTypeMapper;
    private final ApprovalTargetLabelResolver targetLabelResolver;
    /** 申請種別・差分ラベル・未指定マーカーを閲覧者の言語で出す（#667）。未配線sliceでは日本語の既定文言。 */
    @Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;
    /** ROLE型承認者への組織範囲の適用（#743）。未配線sliceでは従来どおり。 */
    @Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    /** 申請者・履歴の氏名解決（#769）。未配線sliceでは氏名なしで返し、画面側のfallbackに任せる。 */
    @Autowired(required = false)
    private SysUserMapper sysUserMapper;

    /** 既存の直接テストconstructorを維持する。child mapperが無いsliceでは全種別扱いにする。 */
    public ApprovalViewServiceImpl(ApprovalRequestMapper requestMapper, ApprovalActionMapper actionMapper,
                                   ApprovalDelegationMapper delegationMapper, ObjectMapper objectMapper,
                                   AuthorizationService authorizationService) {
        this(requestMapper, actionMapper, delegationMapper, objectMapper, authorizationService, null, null);
    }

    @Autowired
    public ApprovalViewServiceImpl(ApprovalRequestMapper requestMapper, ApprovalActionMapper actionMapper,
                                   ApprovalDelegationMapper delegationMapper, ObjectMapper objectMapper,
                                   AuthorizationService authorizationService,
                                   ApprovalDelegationTypeMapper delegationTypeMapper,
                                   ApprovalTargetLabelResolver targetLabelResolver) {
        this.requestMapper = requestMapper;
        this.actionMapper = actionMapper;
        this.delegationMapper = delegationMapper;
        this.objectMapper = objectMapper;
        this.authorizationService = authorizationService;
        this.delegationTypeMapper = delegationTypeMapper;
        this.targetLabelResolver = targetLabelResolver;
    }

    @Override
    public ApprovalRequestListResponse list(String view, String status, long current, long size,
                                            Long userId, String role, Authentication authentication) {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<ApprovalRequest> page =
                PageUtils.safePage(current, size);
        requestMapper.selectVisiblePage(page, userId, "管理者".equals(role), tenant(), LocalDate.now(), view, status);
        // #743: 新規申請は経路解決時に別組織のROLE承認者を候補から外すが、修正前から
        // 審査中の申請はparticipantに残るため、一覧でも組織範囲外のROLE承認者には出さない。
        // 可視性そのものはSQL（participant等）が正で、ここでは組織範囲で隠す分だけを除く。
        // snapshotが無い・閲覧者がsnapshot承認者でない行を詳細用のisVisibleで落とすと、
        // participantとして見えるはずの行まで消えてページ境界も崩れる。
        List<ApprovalRequest> visible = page.getRecords().stream()
                .filter(request -> !isOrganizationScopeHidden(request, userId, role))
                .toList();
        long filtered = page.getRecords().size() - visible.size();
        Map<Long, String> applicantNames = displayNames(
                visible.stream().map(ApprovalRequest::getApplicantId).toList());
        List<ApprovalRequestListItem> records = visible.stream()
                .map(r -> toListItem(r, applicantNames)).toList();
        return new ApprovalRequestListResponse(records, Math.max(0, page.getTotal() - filtered),
                page.getCurrent(), page.getPages());
    }

    @Override
    public ApprovalRequestView detail(Long requestId, Long userId, String role,
                                      Authentication authentication) {
        ApprovalRequest request = requestMapper.selectByIdAndTenant(requestId, tenant());
        if (request == null || !isVisible(request, userId, role)) {
            throw BusinessException.of(404, "error.approval.notFound");
        }
        RouteSnapshot snapshot = read(request.getRouteSnapshotJson(), RouteSnapshot.class);
        List<ApprovalAction> actionRows = actionMapper.selectList(new LambdaQueryWrapper<ApprovalAction>()
                        .eq(ApprovalAction::getTenantId, tenant())
                        .eq(ApprovalAction::getRequestId, requestId)
                        .orderByAsc(ApprovalAction::getActedAt)
                        .orderByAsc(ApprovalAction::getId));
        List<Long> displayNameIds = new ArrayList<>();
        displayNameIds.add(request.getApplicantId());
        actionRows.forEach(a -> {
            displayNameIds.add(a.getApproverUserId());
            displayNameIds.add(a.getDelegatedFrom());
        });
        Map<Long, String> displayNames = displayNames(displayNameIds);
        List<ApprovalActionView> actions = actionRows.stream()
                .map(a -> new ApprovalActionView(a.getId(), a.getStepNo(), a.getApproverUserId(),
                        a.getDelegatedFrom(), a.getAction(), a.getComment(), a.getActedAt(),
                        a.getDelegatedFrom() != null,
                        displayNames.get(a.getApproverUserId()),
                        displayNames.get(a.getDelegatedFrom()))).toList();
        boolean approver = isCurrentApprover(snapshot, request, userId);
        boolean applicant = Objects.equals(request.getApplicantId(), userId);
        Map<String, Object> payload = readMap(request.getPayloadJson());
        return new ApprovalRequestView(request.getId(), request.getRequestNo(), request.getRequestType(),
                request.getTargetType(), request.getTargetId(), request.getTargetVersion(), request.getApplicantId(),
                request.getOrganizationId(), request.getAmountSnapshot(), request.getStatus(), request.getCurrentStep(),
                request.getRequestedAt(), request.getFinalizedAt(),
                targetUrl(request.getTargetType(), request.getTargetId(), payload),
                diffItems(request, payload, authentication), actions,
                maskMap(payload, authentication), approver && "in_review".equals(request.getStatus()),
                approver && "in_review".equals(request.getStatus()), approver && "in_review".equals(request.getStatus()),
                applicant && !TERMINAL.contains(request.getStatus()),
                // エンジンの resubmit は差戻しと競合の両方を受け付ける（競合は現在値から
                // snapshot を再生成する）。競合で再申請ボタンを出さないと、申請者は
                // 取り下げも再申請もできない申請を抱えることになる（#627）。
                applicant && ("returned".equals(request.getStatus()) || "conflict".equals(request.getStatus())),
                requestTypeLabel(request, payload), targetLabel(request, payload),
                displayNames.get(request.getApplicantId()));
    }

    private boolean viewMatches(ApprovalRequest request, String view, Long userId) {
        if (view == null || view.isBlank() || "all".equals(view)) return true;
        if ("mine".equals(view)) return Objects.equals(request.getApplicantId(), userId);
        if ("completed".equals(view)) return TERMINAL.contains(request.getStatus());
        return "inbox".equals(view) && List.of("requested", "in_review").contains(request.getStatus())
                && isCurrentApprover(read(request.getRouteSnapshotJson(), RouteSnapshot.class), request, userId);
    }

    private ApprovalRequestListItem toListItem(ApprovalRequest r, Map<Long, String> applicantNames) {
        Map<String, Object> payload = readMap(r.getPayloadJson());
        return new ApprovalRequestListItem(r.getId(), r.getRequestNo(), r.getRequestType(), r.getTargetType(),
                r.getTargetId(), r.getApplicantId(), r.getAmountSnapshot(), r.getStatus(), r.getCurrentStep(),
                r.getRequestedAt(), r.getFinalizedAt(), targetUrl(r.getTargetType(), r.getTargetId(), payload),
                requestTypeLabel(r, payload), targetLabel(r, payload),
                applicantNames.get(r.getApplicantId()));
    }

    /**
     * 申請者・承認履歴の氏名（#769）。割り当て可能な利用者の一覧（組織scope・有効のみ）で
     * 引くと、他組織・無効・退社した申請者が {@code #ID} になるため、表示専用の照会で
     * 同じtenantの利用者を状態・組織・論理削除を問わず引く。他tenantの名前は出さない。
     * 氏名が空の利用者はログインIDを出し、どちらも無い場合は氏名なし（画面はID表示）。
     */
    private Map<Long, String> displayNames(List<Long> userIds) {
        if (sysUserMapper == null || userIds == null) return Map.of();
        List<Long> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> names = new LinkedHashMap<>();
        sysUserMapper.selectDisplayNamesByIdsAndTenant(ids, tenant()).forEach(user -> {
            String name = user.getRealName() != null && !user.getRealName().isBlank()
                    ? user.getRealName() : user.getUsername();
            if (name != null && !name.isBlank()) {
                names.put(user.getId(), name);
            }
        });
        return names;
    }

    /**
     * 申請種別の表示名（#617）。対象種別だけでは締め／締め解除、送付／取消が区別できない。
     * 契約の状態変更は種別が {@code contract.status} に寄るため、申請した状態で
     * 解約・終了・稼動開始まで分ける。
     */
    private String requestTypeLabel(ApprovalRequest request, Map<String, Object> payload) {
        // #667: 日本語固定で返さず、閲覧者（LocaleContextHolder。APIでもcookieの表示言語が入る）の
        // 言語で出す。種別の表示名は通知・ルート画面と同じ approval.requestType.* を使う。
        if ("contract.status".equals(request.getRequestType())
                || "contract.activate".equals(request.getRequestType())) {
            String next = ApprovalPayloads.displayText(payload, "status");
            if ("解約".equals(next)) return localized("approval.requestTypeVariant.contractCancel", "契約の解約");
            if ("終了".equals(next)) return localized("approval.requestTypeVariant.contractEnd", "契約の終了");
            if ("稼動中".equals(next)) return localized("approval.requestType.contract.activate", "契約の稼動開始");
        }
        if ("invoice.status".equals(request.getRequestType())
                && "void".equals(ApprovalPayloads.displayText(payload, "operation"))) {
            return localized("approval.requestType.invoice.void", "請求書の取消");
        }
        // BP支払は確定と未払への戻しが同じ種別に寄る。戻しを「確定」と出すと
        // 承認者が逆の操作を承認したつもりになる（#617）。
        if ("bp_payment.confirm".equals(request.getRequestType())) {
            return "未払".equals(ApprovalPayloads.displayText(payload, "status"))
                    ? localized("approval.requestTypeVariant.bpPaymentUnpaid", "BP支払の未払戻し")
                    : localized("approval.requestType.bp_payment.confirm", "BP支払の確定");
        }
        String type = request.getRequestType();
        if (messageSource == null) {
            return ApprovalNotificationService.requestTypeLabel(type);
        }
        if (type == null || type.isBlank()) {
            return localized("approval.requestTypeVariant.unspecified", "申請種別不明");
        }
        // use-code-as-default-message=true のため、既定値nullだと欠落時にkey名そのものが返る。
        String label = messageSource.getMessage("approval.requestType." + type, null, "",
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
        // 未知種別は設定の確認に必要なため、#319と同じくコードを落とさない。
        return label != null && !label.isBlank() ? label
                : messageSource.getMessage("approval.requestTypeVariant.unknown", new Object[]{type},
                        ApprovalNotificationService.requestTypeLabel(type),
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private String localized(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /**
     * 差分ラベルの表示名key（#667）。adapterは差分JSONへ日本語ラベルを保存し、休暇・配置・
     * 要員変更はラベル無し（field名のまま）で保存するため、表示時に保存済みの申請も含めて写す。
     * 同じfieldでも対象で意味が違う（status・cancelDate）ため、保存ラベルを先に見る。
     */
    private static final Map<String, String> DIFF_LABEL_KEYS = Map.ofEntries(
            Map.entry("BP支払ステータス", "bpPaymentStatus"), Map.entry("内容", "description"),
            Map.entry("勤怠の状態", "attendanceStatus"), Map.entry("原価単価", "costPrice"),
            Map.entry("売上単価", "sellingPrice"), Map.entry("契約状態", "contractStatus"),
            Map.entry("対象月", "targetMonth"), Map.entry("支払日", "paidDate"),
            Map.entry("理由", "reason"), Map.entry("発生日", "expenseDate"),
            Map.entry("科目", "category"), Map.entry("終了日", "endDate"),
            Map.entry("経費申請の状態", "expenseStatus"), Map.entry("締め状態", "closingStatus"),
            Map.entry("解約日", "cancelDate"), Map.entry("請求ステータス", "invoiceStatus"),
            Map.entry("適用開始月", "applyFromMonth"), Map.entry("金額", "amount"),
            Map.entry("領収書", "receipt"), Map.entry("検収状態", "acceptanceStatus"),
            Map.entry("見積ステータス", "quotationStatus"), Map.entry("注文操作", "orderOperation"),
            Map.entry("タスクステータス", "taskStatus"), Map.entry("免除理由", "waiverReason"),
            Map.entry("是正完了期限", "remedyDeadline"), Map.entry("休暇申請の状態", "leaveStatus"),
            Map.entry("配置計画の状態", "allocationStatus"), Map.entry("状態", "status"),
            Map.entry("スキル", "skills"));
    private static final java.util.Set<String> DIFF_FIELD_KEYS = java.util.Set.of(
            "leaveType", "requestedMinutes", "engineerId", "allocationType", "startDate", "endDate",
            "allocationPercent", "skills", "careers", "fullName", "fullNameKana", "initialName",
            "gender", "birthDate", "nationality", "nearestStation", "prefecture", "railwayCompany",
            "expectedUnitPrice", "availableDate", "experienceYears", "japaneseLevel", "resumeSummary",
            "email", "phone", "before", "after");

    private String localizeDiffLabel(String field, String label) {
        if (messageSource == null || label == null) {
            return label;
        }
        String suffix = DIFF_LABEL_KEYS.get(label);
        if (suffix == null && label.equals(field) && DIFF_FIELD_KEYS.contains(field)) {
            suffix = field;
        }
        return suffix == null ? label : localized("approval.diffLabel." + suffix, label);
    }

    private String targetLabel(ApprovalRequest request, Map<String, Object> payload) {
        return targetLabelResolver == null ? null
                : targetLabelResolver.label(request, payload, tenant());
    }

    /**
     * design §6.3: applicant OR snapshot承認者 OR delegation当事者。
     * ただしROLE型承認者には組織範囲を掛ける（#743の仕様判断）: 別組織のマネージャーは
     * 受信箱・詳細に出ない。本人・管理者・全社範囲者と、明示指定（USER等）の承認者は従来どおり。
     */
    private boolean isVisible(ApprovalRequest request, Long userId, String role) {
        if ("管理者".equals(role) || Objects.equals(request.getApplicantId(), userId)) return true;
        RouteSnapshot snapshot = read(request.getRouteSnapshotJson(), RouteSnapshot.class);
        if (snapshot == null || snapshot.steps() == null) return false;
        boolean roleSlotOnly = true;
        boolean approver = false;
        for (RouteStepGroup step : snapshot.steps()) {
            for (RouteSlot slot : step.slots()) {
                if (slot.candidateUserIds().contains(userId)) {
                    approver = true;
                    if (!"ROLE".equals(slot.approverType())) {
                        roleSlotOnly = false;
                    }
                }
            }
        }
        if (approver) {
            return !roleSlotOnly || withinOrganizationScope(request, snapshot);
        }
        Set<Long> approvers = snapshot.steps().stream().flatMap(s -> s.approverUserIds().stream()).collect(Collectors.toSet());
        if (approvers.isEmpty()) return false;
        LocalDate today = LocalDate.now();
        List<ApprovalDelegation> delegations = delegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                        .eq(ApprovalDelegation::getTenantId, tenant())
                        .in(ApprovalDelegation::getFromUserId, approvers)
                        .eq(ApprovalDelegation::getToUserId, userId)
                        .le(ApprovalDelegation::getValidFrom, today)
                        .and(w -> w.isNull(ApprovalDelegation::getValidTo).or().ge(ApprovalDelegation::getValidTo, today)))
                .stream().filter(d -> requestTypeAllowed(d, request.getRequestType())).toList();
        if (delegations.isEmpty()) return false;
        // 代理元がROLE型slotだけの場合は、代理者にも組織範囲を掛ける。
        boolean delegatedFromNonRoleSlot = snapshot.steps().stream()
                .flatMap(step -> step.slots().stream())
                .filter(slot -> !"ROLE".equals(slot.approverType()))
                .anyMatch(slot -> delegations.stream()
                        .anyMatch(d -> slot.candidateUserIds().contains(d.getFromUserId())));
        return delegatedFromNonRoleSlot || withinOrganizationScope(request, snapshot);
    }

    /**
     * 一覧で組織範囲のために隠す行か（#743）。一覧の可視性はSQLが決めるため、
     * ここで隠すのは「ROLE型slotだけの承認者（またはその代理）で、組織範囲外」の場合だけ。
     * snapshotが読めない・閲覧者がsnapshot承認者でも代理でもない行は隠さない
     * （participantとしてSQLで見えている行を落とさない）。
     */
    private boolean isOrganizationScopeHidden(ApprovalRequest request, Long userId, String role) {
        if ("管理者".equals(role) || Objects.equals(request.getApplicantId(), userId)) return false;
        RouteSnapshot snapshot = read(request.getRouteSnapshotJson(), RouteSnapshot.class);
        if (snapshot == null || snapshot.steps() == null) return false;
        boolean roleSlotOnly = true;
        boolean approver = false;
        for (RouteStepGroup step : snapshot.steps()) {
            for (RouteSlot slot : step.slots()) {
                if (slot.candidateUserIds().contains(userId)) {
                    approver = true;
                    if (!"ROLE".equals(slot.approverType())) {
                        roleSlotOnly = false;
                    }
                }
            }
        }
        if (approver) {
            return roleSlotOnly && !withinOrganizationScope(request, snapshot);
        }
        Set<Long> approvers = snapshot.steps().stream().flatMap(s -> s.approverUserIds().stream()).collect(Collectors.toSet());
        if (approvers.isEmpty()) return false;
        LocalDate today = LocalDate.now();
        List<ApprovalDelegation> delegations = delegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                        .eq(ApprovalDelegation::getTenantId, tenant())
                        .in(ApprovalDelegation::getFromUserId, approvers)
                        .eq(ApprovalDelegation::getToUserId, userId)
                        .le(ApprovalDelegation::getValidFrom, today)
                        .and(w -> w.isNull(ApprovalDelegation::getValidTo).or().ge(ApprovalDelegation::getValidTo, today)))
                .stream().filter(d -> requestTypeAllowed(d, request.getRequestType())).toList();
        if (delegations.isEmpty()) return false;
        boolean delegatedFromNonRoleSlot = snapshot.steps().stream()
                .flatMap(step -> step.slots().stream())
                .filter(slot -> !"ROLE".equals(slot.approverType()))
                .anyMatch(slot -> delegations.stream()
                        .anyMatch(d -> slot.candidateUserIds().contains(d.getFromUserId())));
        return !delegatedFromNonRoleSlot && !withinOrganizationScope(request, snapshot);
    }

    /**
     * 現在の閲覧者（組織範囲を受けるマネージャー）が対象組織の範囲内か（#743）。
     * 対象組織がsnapshotにあればそれを、無ければ（修正前の申請）申請者の所属で判定する。
     */
    private boolean withinOrganizationScope(ApprovalRequest request, RouteSnapshot snapshot) {
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return true;
        }
        Long targetOrganizationId = snapshot == null ? null : snapshot.targetOrganizationId();
        if (targetOrganizationId != null
                && organizationScopeService.allowedOrganizationIds(LocalDate.now())
                        .contains(targetOrganizationId)) {
            return true;
        }
        return organizationScopeService.isAllowedUser(request.getApplicantId(), LocalDate.now());
    }

    private boolean isCurrentApprover(RouteSnapshot snapshot, ApprovalRequest request, Long userId) {
        if (snapshot == null || request.getCurrentStep() == null) return false;
        RouteStepGroup step = snapshot.steps().stream().filter(s -> s.stepNo() == request.getCurrentStep()).findFirst().orElse(null);
        if (step == null) return false;
        if (step.approverUserIds().contains(userId)) {
            // #743: ROLE型slotだけの承認者は組織範囲外なら承認操作も出さない。
            boolean nonRoleSlot = step.slots().stream()
                    .anyMatch(slot -> !"ROLE".equals(slot.approverType())
                            && slot.candidateUserIds().contains(userId));
            return nonRoleSlot || withinOrganizationScope(request, snapshot);
        }
        LocalDate today = LocalDate.now();
        boolean delegated = step.approverUserIds().stream().anyMatch(owner -> delegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                .eq(ApprovalDelegation::getTenantId, tenant())
                .eq(ApprovalDelegation::getFromUserId, owner).eq(ApprovalDelegation::getToUserId, userId)
                .le(ApprovalDelegation::getValidFrom, today)
                .and(w -> w.isNull(ApprovalDelegation::getValidTo).or().ge(ApprovalDelegation::getValidTo, today)))
                .stream().anyMatch(d -> requestTypeAllowed(d, request.getRequestType())));
        if (!delegated) return false;
        // #743: 代理元がROLE型slotだけなら代理者にも組織範囲を掛ける。
        boolean nonRoleSlot = step.slots().stream()
                .anyMatch(slot -> !"ROLE".equals(slot.approverType()));
        return nonRoleSlot || withinOrganizationScope(request, snapshot);
    }

    /** child table is the authority; no child rows mean all request types. */
    private boolean requestTypeAllowed(ApprovalDelegation d, String requestType) {
        if (delegationTypeMapper == null || d.getId() == null) {
            return true;
        }
        List<String> types = delegationTypeMapper.selectRequestTypes(d.getId(), tenant());
        return types == null || types.isEmpty() || types.contains(requestType);
    }

    private List<ApprovalDiffItem> diffItems(ApprovalRequest request, Map<String, Object> payload,
                                             Authentication authentication) {
        String json = request.getDiffJson();
        Object parsed = json == null || json.isBlank() ? Map.of() : read(json, Object.class);
        List<ApprovalDiffItem> result = new ArrayList<>();
        if (parsed instanceof Map<?, ?> map) {
            normalizeDiff(request, payload, map)
                    .forEach((key, value) -> addDiff(result, key, value, authentication));
        } else if (parsed instanceof List<?> list) {
            for (Object value : list) {
                if (value instanceof Map<?, ?> item) {
                    String field = text(item, "field", text(item, "key", text(item, "name", "field")));
                    addDiff(result, field, item, authentication);
                }
            }
        }
        return result;
    }

    /**
     * 保存済みの旧い差分形を表示できる形へ読み替える（#615/#616/#618）。
     * adapterを直しても、既に承認待ちの申請は「準備中 → status」「送付済 → 送付済」
     * 「afterStatus／beforeStatus」のまま残り、承認者は内容を知らないまま承認することになる。
     * 申請内容はpayloadに残っているため、旧形と分かるものだけpayloadから組み直す。
     * 変更前が保存されていない項目（旧い単価改定の単価等）は空欄のままにし、現在値で埋めない。
     */
    private Map<String, Object> normalizeDiff(ApprovalRequest request, Map<String, Object> payload,
                                              Map<?, ?> stored) {
        Map<String, Object> diff = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : stored.entrySet()) {
            diff.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        String type = request.getRequestType() == null ? "" : request.getRequestType();
        if (type.startsWith("contract.") && diff.get("operation") instanceof Map<?, ?> operation
                && List.of("status", "revisePrice").contains(String.valueOf(operation.get("after")))) {
            return legacyContractDiff(request, payload, operation);
        }
        if (("invoice.void".equals(type)
                || "void".equals(ApprovalPayloads.displayText(payload, "operation")))
                && type.startsWith("invoice.")) {
            Object before = diff.get("status") instanceof Map<?, ?> status ? status.get("before") : "";
            diff.put("status", ApprovalPayloads.diff("請求ステータス", before, "無効（取消）"));
            return diff;
        }
        if ("bp_payment.confirm".equals(type) && !diff.containsKey("paidDate")
                && "支払済".equals(ApprovalPayloads.displayText(payload, "status"))) {
            // 未払へ戻す旧申請のpayloadに残った支払日は適用時に消えるため、
            // その日付で支払われるかのように補わない（#615）。
            String paidDate = ApprovalPayloads.displayText(payload, "paidDate");
            if (!paidDate.isEmpty()) {
                diff.put("paidDate", ApprovalPayloads.diff("支払日", "", paidDate));
            }
        }
        if (diff.containsKey("beforeStatus") || diff.containsKey("afterStatus")) {
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("status", ApprovalPayloads.diff(statusLabel(request.getTargetType()),
                    diff.remove("beforeStatus"), diff.remove("afterStatus")));
            Object reason = diff.remove("reason");
            if (reason != null && !(reason instanceof Map)) {
                normalized.put("reason", ApprovalPayloads.diff("理由", "", reason));
            } else if (reason != null) {
                normalized.put("reason", reason);
            }
            normalized.putAll(diff);
            diff = normalized;
            if ("expense.request".equals(type)) {
                putPayloadItem(diff, payload, "expenseDate", "発生日");
                putPayloadItem(diff, payload, "category", "科目");
                putPayloadItem(diff, payload, "amount", "金額");
                putPayloadItem(diff, payload, "description", "内容");
            }
        }
        return diff;
    }

    private Map<String, Object> legacyContractDiff(ApprovalRequest request, Map<String, Object> payload,
                                                   Map<?, ?> operation) {
        Map<String, Object> diff = new LinkedHashMap<>();
        if ("revisePrice".equals(String.valueOf(operation.get("after")))) {
            diff.put("sellingPrice", ApprovalPayloads.diff("売上単価", "",
                    ApprovalPayloads.decimalOrNull(payload, "sellingPrice")));
            diff.put("costPrice", ApprovalPayloads.diff("原価単価", "",
                    ApprovalPayloads.decimalOrNull(payload, "costPrice")));
            diff.put("applyFromMonth", ApprovalPayloads.diff("適用開始月", "",
                    ApprovalPayloads.displayText(payload, "applyFromMonth")));
            String reason = ApprovalPayloads.displayText(payload, "reason");
            if (!reason.isEmpty()) {
                diff.put("reason", ApprovalPayloads.diff("理由", "", reason));
            }
            return diff;
        }
        String next = ApprovalPayloads.displayText(payload, "status");
        diff.put("status", ApprovalPayloads.diff("契約状態", operation.get("before"), next));
        String cancelDate = ApprovalPayloads.displayText(payload, "cancelDate");
        // 新しい差分と同じ規則（#615・#768）: 解約は解約日を、終了は実終了日
        // （明示日、無ければ承認日と元の終了日の早い方）を end_date へ書く。
        // 旧差分には変更前の終了日が無いため、現在の契約の終了日を変更前として
        // 出す。現在の契約を確認できない場合は、明示日がある時だけ出す
        // （未指定の短縮は推測で出さない）。
        if ("解約".equals(next) && !cancelDate.isEmpty()) {
            diff.put("cancelDate", ApprovalPayloads.diff("解約日", "", cancelDate));
        } else if ("終了".equals(next)) {
            java.time.LocalDate currentEnd = targetLabelResolver == null ? null
                    : targetLabelResolver.contractEndDate(request.getTargetId(), tenant());
            boolean endMissing = targetLabelResolver != null
                    && targetLabelResolver.contractEndDateMissing(request.getTargetId(), tenant());
            boolean writesEnd = !cancelDate.isEmpty()
                    ? currentEnd == null || !cancelDate.equals(currentEnd.toString())
                    : endMissing || (currentEnd != null
                            && currentEnd.isAfter(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))));
            if (writesEnd) {
                diff.put("cancelDate", ApprovalPayloads.diff("終了日",
                        currentEnd == null ? "" : currentEnd.toString(),
                        cancelDate.isEmpty() ? ApprovalPayloads.UNSPECIFIED_APPROVAL_DATE : cancelDate));
            }
        }
        return diff;
    }

    private String statusLabel(String targetType) {
        return switch (targetType == null ? "" : targetType.toUpperCase()) {
            case "EXPENSE_REQUEST" -> "経費申請の状態";
            case "ATTENDANCE_MONTH" -> "勤怠の状態";
            case "LEAVE_REQUEST" -> "休暇申請の状態";
            case "ALLOCATION_PLAN" -> "配置計画の状態";
            default -> "状態";
        };
    }

    /** 承認で変わらない申請内容。変更前後とも同じ値で出し、変更扱いにしない。 */
    private void putPayloadItem(Map<String, Object> diff, Map<String, Object> payload,
                                String field, String label) {
        Object value = payload.get(field);
        if (value != null && !String.valueOf(value).isBlank() && !diff.containsKey(field)) {
            diff.put(field, ApprovalPayloads.diff(label, value, value));
        }
    }

    private void addDiff(List<ApprovalDiffItem> result, String field, Object value, Authentication authentication) {
        Object before = value instanceof Map<?, ?> m ? m.get("before") : null;
        Object after = value instanceof Map<?, ?> m ? m.get("after") : value;
        String label = value instanceof Map<?, ?> m ? text(m, "label", text(m, "fieldLabel", field)) : field;
        boolean changed = value instanceof Map<?, ?> m && m.get("changed") instanceof Boolean b ? b
                : !Objects.equals(before, after);
        boolean masked = sensitive(field) && !canViewField(field, authentication);
        result.add(new ApprovalDiffItem(field, localizeDiffLabel(field, label),
                masked ? null : localizeDiffValue(before),
                masked ? null : localizeDiffValue(after), changed, masked));
    }

    /** 保存用マーカー（未指定＝承認日）を閲覧者の言語で解決する。 */
    private Object localizeDiffValue(Object value) {
        if (!ApprovalPayloads.UNSPECIFIED_APPROVAL_DATE.equals(value)) {
            return value;
        }
        return messageSource == null ? "未指定（承認日）"
                : messageSource.getMessage(ApprovalPayloads.UNSPECIFIED_APPROVAL_DATE, null,
                        "未指定（承認日）", org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private Map<String, Object> maskMap(Map<String, Object> source, Authentication authentication) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, maskValue(key, value, authentication)));
        return result;
    }

    private Object maskValue(String field, Object value, Authentication authentication) {
        if (sensitive(field) && !canViewField(field, authentication)) return null;
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            map.forEach((key, item) -> nested.put(String.valueOf(key), maskValue(String.valueOf(key), item, authentication)));
            return nested;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(item -> maskValue(field, item, authentication)).toList();
        }
        return value;
    }

    private boolean canViewField(String field, Authentication authentication) {
        String normalized = field == null ? "" : field.toLowerCase();
        String action = normalized.contains("cost") || normalized.contains("profit") || normalized.contains("margin")
                ? "contract.cost.view"
                : normalized.contains("salary") || normalized.contains("wage") || normalized.contains("payroll")
                ? "payroll.view"
                : normalized.contains("bank") || normalized.contains("account")
                ? "bp-company.bank-account.view"
                : "bp-company.view";
        return authorizationService.isAllowed(authentication, action);
    }

    private boolean sensitive(String field) {
        String normalized = field == null ? "" : field.toLowerCase();
        return normalized.contains("cost") || normalized.contains("profit") || normalized.contains("margin")
                || normalized.contains("salary") || normalized.contains("wage") || normalized.contains("payroll")
                || normalized.contains("bank") || normalized.contains("account");
    }

    /**
     * 承認対象への導線（#746）。遷移先画面が実際に読むパラメータだけを使う。
     * 以前は一律 {@code ?id=} で、見積（{@code openId} のみ読む）・契約一覧など
     * 対象が開かない画面が大半だった。注文（SALES_ORDER）は分岐自体が無かった。
     *
     * <p>対象行の特定に月・親IDが要る種別は申請時payloadの値を使う。payloadは
     * 汎用申請API経由では申請者が自由に書けるため、数値・年月・日付の形式を
     * 検証できた値だけをURLへ入れる（形式が合わなければその部分を付けない）。
     */
    private String targetUrl(String type, Long id, Map<String, Object> payload) {
        if (type == null) return null;
        // 月次締めは対象行を持たず targetId が null のため、id の有無より先に判定する。
        if ("MONTHLY_CLOSING".equalsIgnoreCase(type)) return "/monthly-closing";
        if (id == null) return null;
        return switch (type.toUpperCase()) {
            // quotation.js / sales-order.js が読むのは openId（契約・文書台帳からの導線と同じ）。
            case "QUOTATION" -> "/quotation?openId=" + id;
            case "SALES_ORDER" -> "/sales-order?openId=" + id;
            // 契約は一覧のパラメータではなく詳細ページへ直接行く。
            case "CONTRACT" -> "/contract/detail/" + id;
            // invoice.js の invoiceId は督促モーダルを開くため使わない（#652）。openId は対象行の強調。
            case "INVOICE" -> "/invoice?openId=" + id;
            // BP支払は請求画面のBP支払タブにある（BP会社一覧ではない）。
            case "BP_PAYMENT" -> "/invoice?tab=bp-payment&bpPaymentId=" + id;
            // S14 engineer-self-service-portal-v2（T089/T091）。各画面JSが openId で詳細を開く。
            case "CHANGE_REQUEST" -> "/engineer-change-requests?openId=" + id;
            case "EXPENSE_REQUEST" -> "/expenses?openId=" + id;
            // 検収一覧は対象月で絞るため、payloadの workMonth が無いと別月の対象は出ない。
            case "ACCEPTANCE" -> {
                String workMonth = payloadMonth(payload, "workMonth");
                yield workMonth == null
                        ? "/acceptance?acceptanceId=" + id
                        : "/acceptance?workMonth=" + workMonth + "&acceptanceId=" + id;
            }
            // 休暇管理は開始日の月で絞る。leaveId は対象行の強調用。
            case "LEAVE_REQUEST" -> {
                String month = payloadDateMonth(payload, "startDate");
                yield month == null
                        ? "/leave?leaveId=" + id
                        : "/leave?month=" + month + "&leaveId=" + id;
            }
            // 雇用勤怠管理は月×要員の行が対象。payloadの engineerId / workMonth でその行を指す。
            case "ATTENDANCE_MONTH" -> {
                String month = payloadMonth(payload, "workMonth");
                String engineerId = payloadId(payload, "engineerId");
                if (month == null) yield "/work-record/attendance";
                yield "/work-record/attendance?month=" + month
                        + (engineerId == null ? "" : "&engineerId=" + engineerId);
            }
            // 配賦計画の編集・確認は要員詳細の配賦欄にある。
            case "ALLOCATION_PLAN" -> {
                String engineerId = payloadId(payload, "engineerId");
                yield engineerId == null ? null : "/engineer/detail?id=" + engineerId;
            }
            // ライフサイクルは案件詳細の中にタスク一覧がある。payloadの caseId が案件。
            case "LIFECYCLE_TASK" -> {
                String caseId = payloadId(payload, "caseId");
                yield caseId == null ? "/lifecycle" : "/lifecycle/" + caseId;
            }
            // BP口座はBP会社詳細の口座一覧にある。payloadの bpCompanyId が親会社。
            case "BP_BANK_ACCOUNT" -> {
                String bpCompanyId = payloadId(payload, "bpCompanyId");
                yield bpCompanyId == null
                        ? "/bp-company/list"
                        : "/bp-company/" + bpCompanyId + "?bankAccountId=" + id;
            }
            default -> null;
        };
    }

    /** payloadのID値。数字だけのときだけURLへ使える形で返す。 */
    private String payloadId(Map<String, Object> payload, String key) {
        String value = ApprovalPayloads.displayText(payload, key);
        return value.matches("\\d+") ? value : null;
    }

    /** payloadの年月（yyyy-MM）値。形式が合うときだけ返す。 */
    private String payloadMonth(Map<String, Object> payload, String key) {
        String value = ApprovalPayloads.displayText(payload, key);
        return value.matches("\\d{4}-(0[1-9]|1[0-2])") ? value : null;
    }

    /** payloadの日付（yyyy-MM-dd）値から年月部分だけを返す。 */
    private String payloadDateMonth(Map<String, Object> payload, String key) {
        String value = ApprovalPayloads.displayText(payload, key);
        return value.matches("\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])")
                ? value.substring(0, 7) : null;
    }

    private String text(Map<?, ?> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private <T> T read(String json, Class<T> type) {
        if (json == null || json.isBlank()) return type.cast(Collections.emptyMap());
        try { return objectMapper.readValue(json, type); }
        catch (Exception e) { return type == RouteSnapshot.class ? null : type.cast(Collections.emptyMap()); }
    }

    @SuppressWarnings("unchecked")
    private <T> T read(String json, TypeReference<T> type) {
        try { return objectMapper.readValue(json, type); }
        catch (Exception e) { return (T) List.of(); }
    }

    private Map<String, Object> readMap(String json) {
        try { return objectMapper.readValue(json, new TypeReference<>() {}); }
        catch (Exception e) { return Map.of(); }
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
