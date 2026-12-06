package com.ses.service.impl;

import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.organization.LegalEntityAssignmentPreview;
import com.ses.dto.organization.LegalEntityAssignmentRequest;
import com.ses.dto.organization.LegalEntityUsageCount;
import com.ses.entity.AuditLog;
import com.ses.entity.CostCenter;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.LegalEntityUsageMapper;
import com.ses.service.AuditLogService;
import com.ses.service.CostCenterService;
import com.ses.service.OrganizationLegalEntityService;
import com.ses.service.OrganizationService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 全ての組織へ同じ法人を割り当てる。
 *
 * <p>個別の編集では、参照のある組織の法人は変えられず（{@code error.organization.legalEntityChangeReferenced}）、子の組織は親と同じ
 * 法人でなければならない。組織が使われ始めた後に法人を決める・入力の誤りを直す道がこの操作である。</p>
 *
 * <ul>
 *   <li>組織の行（NF01 lock rank 6）をID昇順に排他 lock し、lock の後に数え直す。対象が確認画面から変わっていれば（増減・版・
 *       番号）409 で何も書かない。違う番号の割当てが同時に来ても、後の方はここで止まる。</li>
 *   <li>別の番号が付いた業務の記録が1件でもあれば 409 にする（付け替えると、その記録が法人の境界で見えなくなる）。</li>
 *   <li>割り当てた結果、同じコードで期間の重なる組織・原価部門ができるなら 409 にする。</li>
 *   <li>法人の番号は組織の部分木の述語が読む列ではないため、組織部分木epochは進めない。管理者の人数・割当にも触れない
 *       （{@code AdministratorContinuityGuard} の対象の利用者の行を lock・更新しない）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class OrganizationLegalEntityServiceImpl implements OrganizationLegalEntityService {

    private static final String AUDIT_METHOD = "ORG_LEGAL";
    private static final String AUDIT_CODE = "ORGANIZATION_LEGAL_ENTITY_ASSIGNED";
    private static final String AUDIT_URI = "/api/organizations/legal-entity/assign";
    private static final int AUDIT_STATE_MAX_LENGTH = 255;

    private final OrganizationService organizationService;
    private final CostCenterService costCenterService;
    private final LegalEntityUsageMapper legalEntityUsageMapper;
    private final AuditLogService auditLogService;

    @Override
    public List<Long> usedLegalEntityIds() {
        return legalEntityUsageMapper.selectUsedLegalEntityIds();
    }

    @Override
    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public LegalEntityAssignmentPreview preview(Long legalEntityId) {
        requireValid(legalEntityId);
        return count(legalEntityId, organizationService.list(), costCenterService.list());
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public LegalEntityAssignmentPreview assign(LegalEntityAssignmentRequest request) {
        if (request == null) {
            throw BusinessException.of(400, "error.organization.legalEntity.invalid");
        }
        Long legalEntityId = request.legalEntityId();
        requireValid(legalEntityId);
        // rank 6: 全ての組織をID昇順にX lockし、lock後の現在値で数え直す。
        List<OrganizationUnit> organizations = organizationService.lockAllOrganizations();
        List<CostCenter> costCenters = costCenterService.list();
        LegalEntityAssignmentPreview current = count(legalEntityId, organizations, costCenters);
        if (!current.fingerprint().equals(request.fingerprint())) {
            throw BusinessException.of(409, "error.organization.legalEntity.stale");
        }
        if (!current.otherRecords().isEmpty()) {
            throw BusinessException.of(409, "error.organization.legalEntity.inUse");
        }
        if (!current.codeConflicts().isEmpty()) {
            throw BusinessException.of(409, "error.organization.legalEntity.codeConflict");
        }
        try {
            organizationService.assignLegalEntity(organizations, legalEntityId);
            costCenterService.assignLegalEntity(costCenters, legalEntityId);
        } catch (DuplicateKeyException e) {
            // 論理削除された組織が同じコード・同じ開始日で残っている（一意索引は削除済みの行も数える）。
            throw BusinessException.of(409, "error.organization.legalEntity.codeConflict");
        }
        audit(current);
        return current;
    }

    private LegalEntityAssignmentPreview count(Long legalEntityId, List<OrganizationUnit> organizations,
                                               List<CostCenter> costCenters) {
        int unset = 0;
        int different = 0;
        TreeSet<Long> currentIds = new TreeSet<>();
        for (OrganizationUnit organization : organizations) {
            Long value = organization.getLegalEntityId();
            if (value == null) {
                unset++;
            } else {
                currentIds.add(value);
                if (!value.equals(legalEntityId)) {
                    different++;
                }
            }
        }
        int costCenterChange = (int) costCenters.stream()
                .filter(center -> !Objects.equals(center.getLegalEntityId(), legalEntityId)).count();
        List<LegalEntityUsageCount> other = legalEntityUsageMapper.countOtherLegalEntity(legalEntityId);
        List<String> conflicts = codeConflicts(organizations, costCenters);
        return new LegalEntityAssignmentPreview(legalEntityId, organizations.size(), unset, different,
                unset + different, costCenters.size(), costCenterChange, List.copyOf(currentIds), other,
                legalEntityUsageMapper.countWithoutLegalEntity(), conflicts, other.isEmpty() && conflicts.isEmpty(),
                fingerprint(legalEntityId, organizations, costCenters));
    }

    /**
     * 割り当てる番号と、対象の組織・原価部門の ID・版・番号の SHA-256（ID昇順。内容は画面へ出ない）。番号を含めるのは、ある番号の件数の
     * 確認を、別の番号の割当てに使えないようにするため。
     */
    private static String fingerprint(Long legalEntityId, List<OrganizationUnit> organizations,
                                      List<CostCenter> costCenters) {
        TreeMap<String, String> rows = new TreeMap<>();
        rows.put("N", String.valueOf(legalEntityId));
        organizations.forEach(unit -> rows.put("O" + unit.getId(), unit.getVersion() + ":" + unit.getLegalEntityId()));
        costCenters.forEach(center -> rows.put("C" + center.getId(), center.getVersion() + ":" + center.getLegalEntityId()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(rows.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 同じ番号にすると、同じコードで期間が重なる組織・原価部門のコード。 */
    private static List<String> codeConflicts(List<OrganizationUnit> organizations, List<CostCenter> costCenters) {
        TreeSet<String> codes = new TreeSet<>();
        for (int i = 0; i < organizations.size(); i++) {
            OrganizationUnit left = organizations.get(i);
            for (int j = i + 1; j < organizations.size(); j++) {
                OrganizationUnit right = organizations.get(j);
                if (left.getCode() != null && left.getCode().equals(right.getCode())
                        && overlaps(left.getValidFrom(), left.getValidTo(), right.getValidFrom(), right.getValidTo())) {
                    codes.add(left.getCode());
                }
            }
        }
        for (int i = 0; i < costCenters.size(); i++) {
            CostCenter left = costCenters.get(i);
            for (int j = i + 1; j < costCenters.size(); j++) {
                CostCenter right = costCenters.get(j);
                if (left.getCode() != null && left.getCode().equals(right.getCode())
                        && overlaps(left.getValidFrom(), left.getValidTo(), right.getValidFrom(), right.getValidTo())) {
                    codes.add(left.getCode());
                }
            }
        }
        return new ArrayList<>(codes);
    }

    private static boolean overlaps(LocalDate from1, LocalDate to1, LocalDate from2, LocalDate to2) {
        LocalDate end1 = to1 == null ? LocalDate.MAX : to1;
        LocalDate end2 = to2 == null ? LocalDate.MAX : to2;
        return from1 != null && from2 != null && !from1.isAfter(end2) && !from2.isAfter(end1);
    }

    private static void requireValid(Long legalEntityId) {
        if (legalEntityId == null || legalEntityId < 1 || legalEntityId > MAX_LEGAL_ENTITY_ID) {
            throw BusinessException.of(400, "error.organization.legalEntity.invalid");
        }
    }

    /** 変更の前後の番号と件数を必須の監査に残す（書けなければ割当てごと rollback する）。 */
    private void audit(LegalEntityAssignmentPreview preview) {
        AuditLog entry = new AuditLog();
        entry.setUsername(SecurityUtils.currentUsername());
        entry.setMethod(AUDIT_METHOD);
        entry.setUri(AUDIT_URI);
        entry.setStatus(200);
        entry.setApplicationCode(AUDIT_CODE);
        entry.setSuccessFlag(true);
        entry.setReferenceType("ORGANIZATION");
        entry.setActorType(ActorType.HUMAN.name());
        entry.setConfirmationSource(ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(SecurityUtils.currentUserId());
        entry.setCorrelationId(UUID.randomUUID().toString());
        entry.setBeforeState(limit("legalEntityIds=" + preview.currentLegalEntityIds()
                + ";unset=" + preview.organizationUnset()));
        entry.setAfterState(limit("legalEntityId=" + preview.legalEntityId()
                + ";organizations=" + preview.organizationChange() + ";costCenters=" + preview.costCenterChange()));
        auditLogService.recordDomainEventRequired(entry);
    }

    private static String limit(String value) {
        return value.length() <= AUDIT_STATE_MAX_LENGTH ? value : value.substring(0, AUDIT_STATE_MAX_LENGTH);
    }
}
