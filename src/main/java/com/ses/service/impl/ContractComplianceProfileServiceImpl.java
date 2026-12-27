package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.common.OptionDto;
import com.ses.dto.compliance.ContractComplianceProfileDetailDto;
import com.ses.dto.compliance.ContractComplianceProfileSaveDto;
import com.ses.entity.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.DispatchOffice;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.OvertimeAgreementMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.ContractComplianceProfileService;
import com.ses.service.ContractService;
import com.ses.service.MenuCacheService;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * T063 A1: 契約compliance profileの取得・保存（design §5.3のfield mask適用）。
 *  - 管理者/HR: 全field（P0_FULL）
 *  - マネージャー: 待遇・保険・苦情詳細・雇用安定措置・抵触日例外はmask（P1_MASK）。
 *    保存時はsensitive fieldを「省略=現値維持・異なる値=reject」で保護する（画面maskによる誤消去を防ぐ）。
 *  - 営業: 契約遂行に必要な限定fieldのみ（P2_LIMITED）。書き込み不可。
 * maskはexport/PDF（T064）と同一のallow-listを共有する（design §5.3・field-mapping §2.1）。
 * findingsはcompliance menu権限（canViewCompliance）がある場合のみ返す。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractComplianceProfileServiceImpl implements ContractComplianceProfileService {

    /** マネージャー（P1_MASK）でmaskするsensitive field（待遇・保険・苦情詳細・雇用安定措置・抵触日例外）。 */
    static final List<String> SENSITIVE_FIELDS = com.ses.service.compliance.ComplianceFieldMask.SENSITIVE_FIELDS;

    /** 営業（P2_LIMITED）が見られる限定field（契約遂行に必要な業務項目）。 */
    static final List<String> P2_ALLOWED_FIELDS = com.ses.service.compliance.ComplianceFieldMask.P2_ALLOWED_FIELDS;

    /** T066 gateまでのserver管理field（保存DTOに含めず、画面の編集対象にしない）。 */
    static final List<String> SERVER_MANAGED_FIELDS = List.of(
            "retentionDueDate", "legalHoldFlag");

    private final ContractService contractService;
    private final ContractComplianceProfileMapper profileMapper;
    private final ComplianceFindingMapper findingMapper;
    private final WorkplaceMapper workplaceMapper;
    private final WorkplaceUnitMapper workplaceUnitMapper;
    private final DispatchOfficeMapper dispatchOfficeMapper;
    private final CustomerMapper customerMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final SysUserMapper sysUserMapper;
    private final CustomerContactMapper customerContactMapper;
    private final OvertimeAgreementMapper overtimeAgreementMapper;
    private final DataScopeService dataScopeService;
    private final ObjectProvider<MenuCacheService> menuCacheServiceProvider;
    private final ObjectMapper objectMapper;

    /** 労使協定台帳（#1026）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborAgreementMapper laborAgreementMapper;
    /** 要員の雇用条件（#1096の協定対象の照合）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    /** 抵触日の判定（#1025）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.compliance.LimitationDateService limitationDateService;
    /** 複数休憩（#1024）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ComplianceBreakDetailMapper breakDetailMapper;
    /** 事業報告の業務の分類（#1028）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DispatchBusinessClassificationMapper businessClassificationMapper;

    @Override
    public ContractComplianceProfileDetailDto detail(Long contractId) {
        Contract contract = requireVisibleContract(contractId);
        String role = SecurityUtils.currentRole();
        ContractComplianceProfile profile = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contractId));
        ContractComplianceProfile display = profile == null ? null : copy(profile);
        if (display != null) {
            applyMask(display, role);
        }
        ContractComplianceProfileDetailDto dto = new ContractComplianceProfileDetailDto();
        dto.setContractId(contractId);
        dto.setContractType(contract.getContractType());
        dto.setContractNo(contract.getContractNo());
        com.ses.entity.Engineer engineer = contract.getEngineerId() == null ? null
                : engineerMapper.selectById(contract.getEngineerId());
        dto.setEngineerName(engineer == null ? null : engineer.getFullName());
        com.ses.entity.Customer customer = contract.getCustomerId() == null ? null
                : customerMapper.selectById(contract.getCustomerId());
        dto.setCustomerName(customer == null ? null : customer.getCompanyName());
        com.ses.entity.Project project = contract.getProjectId() == null ? null
                : projectMapper.selectById(contract.getProjectId());
        dto.setProjectName(project == null ? null : project.getProjectName());
        dto.setProfile(display);
        dto.setProfileExists(profile != null);
        boolean adminOrHr = "管理者".equals(role) || "HR".equals(role);
        List<ComplianceFinding> findings = canViewCompliance(role)
                ? findingMapper.selectList(new LambdaQueryWrapper<ComplianceFinding>()
                        .eq(ComplianceFinding::getContractId, contractId)
                        .orderByDesc(ComplianceFinding::getDetectedAt))
                : List.of();
        findings.forEach(f -> com.ses.service.compliance.ClientNoticeChangeRule.maskForViewer(f, adminOrHr));
        dto.setFindings(findings);
        dto.setWorkplaces(workplaceOptions(contract.getCustomerId(),
                profile == null ? null : profile.getWorkplaceId()));
        dto.setWorkplaceUnits(workplaceUnitOptions(contract.getCustomerId(),
                profile == null ? null : profile.getWorkplaceUnitId()));
        dto.setDispatchOffices(dispatchOfficeOptions(contract.getLegalEntityId(),
                profile == null ? null : profile.getDispatchOfficeId()));
        dto.setBusinessClassifications(businessClassificationOptions());
        dto.setCustomerContacts(customerContactOptions(contract.getCustomerId()));
        dto.setDispatchResponsibleUsers(dispatchResponsibleUserOptions());
        dto.setOvertimeAgreements(overtimeAgreementOptions());
        // 労使協定の選択肢は管理者・HRだけ。マネージャーには協定の期限だけ、
        // 営業には協定対象か否か（profileのflag）だけを見せる（#1026）。
        dto.setLaborAgreements(adminOrHr
                ? laborAgreementOptions(profile == null ? null : profile.getLaborAgreementId())
                : List.of());
        dto.setLaborAgreementValidTo("営業".equals(role) || profile == null
                ? null : laborAgreementValidTo(profile.getLaborAgreementId()));
        dto.setLimitationAssessment(limitationAssessment(contract, profile, role));
        dto.setBreakDetails(breakDetails(contractId, profile));
        // 既定文は長文項目（機微）のため管理者・HRだけに返す（#1024）。
        dto.setDispatchOfficeDefaultTexts(
                "FULL".equals(maskLevel(role)) ? dispatchOfficeDefaultTexts() : Map.of());
        dto.setMaskLevel(maskLevel(role));
        dto.setCanEdit(!"営業".equals(role));
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ContractComplianceProfileDetailDto save(Long contractId, String rawBody) {
        Contract contract = requireVisibleContract(contractId);
        String role = SecurityUtils.currentRole();
        if ("営業".equals(role)) {
            throw BusinessException.of(403, "contract.compliance.writeDenied");
        }
        JsonNode root = parse(rawBody);
        List<String> editable = editableFields();
        List<String> missing = new ArrayList<>();
        for (String field : editable) {
            if (!root.has(field)) {
                missing.add(field);
            }
        }
        if (isMaskedRole(role)) {
            // masked roleはsensitive fieldを省略できる（省略=現値維持）。省略キーの存在チェックはしない。
            missing.removeAll(SENSITIVE_FIELDS);
            // 待遇方式・協定対象もマネージャーは変更できないため省略=現値維持とする（#1194。
            // 画面の選択欄の既定値を送ると、profileが無い契約では現値nullと食い違い403になっていた）。
            missing.removeAll(List.of("treatmentScheme", "agreementTargetFlag"));
        }
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "contract.compliance.missingFields", String.join(",", missing));
        }
        ContractComplianceProfileSaveDto dto;
        try {
            dto = objectMapper.convertValue(root, ContractComplianceProfileSaveDto.class);
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(400, "contract.compliance.invalidBody");
        }
        ContractComplianceProfile existing = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contractId));
        validate(dto, contract, existing, isMaskedRole(role));
        if (!isMaskedRole(role)) {
            normalizeInsurance(dto);
            normalizeLimitationExemption(dto, contract, existing);
        }
        applyDefaultDispatchOffice(dto, contract);
        syncLegacyBreakColumns(dto);
        if (isMaskedRole(role)) {
            guardSensitiveUnchanged(root, existing);
            guardTreatmentUnchanged(root, dto, existing);
        }
        if (existing == null) {
            ContractComplianceProfile entity = new ContractComplianceProfile();
            BeanUtils.copyProperties(dto, entity);
            entity.setContractId(contractId);
            entity.setTenantId("default");
            profileMapper.insert(entity);
        } else {
            if (dto.getVersion() == null) {
                throw BusinessException.of(400, "contract.compliance.versionRequired");
            }
            if (!dto.getVersion().equals(existing.getVersion())) {
                throw BusinessException.of(409, "contract.compliance.versionConflict");
            }
            // masked roleはsensitive fieldをpayloadへ含めないため、DTOのnullで現値を上書きしない。
            // guardSensitiveUnchangedが変更をrejectしたうえで、現値をrestoreして保存する（画面maskによる誤消去防止）。
            Map<String, Object> preservedSensitive = isMaskedRole(role)
                    ? preserveSensitive(existing) : Map.of();
            BeanUtils.copyProperties(dto, existing);
            restoreSensitive(existing, preservedSensitive);
            existing.setContractId(contractId);
            existing.setTenantId("default");
            int rows = profileMapper.updateById(existing);
            if (rows == 0) {
                throw BusinessException.of(409, "contract.compliance.versionConflict");
            }
        }
        saveBreakDetails(contract, dto);
        return detail(contractId);
    }

    // ===== 参照・権限 =====

    private Contract requireVisibleContract(Long contractId) {
        Contract contract = contractService.getById(contractId);
        if (contract == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedContract(contractId);
        return contract;
    }

    /** compliance menu権限を再チェックする（MonthlyClosingServiceImpl.canViewComplianceと同じ方式・fail-closed）。 */
    private boolean canViewCompliance(String role) {
        try {
            MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
            return com.ses.service.compliance.ComplianceAccessControl.canViewCompliance(role, menuCacheService);
        } catch (Exception e) {
            log.warn("compliance menu権限の確認に失敗したためfindingsを非表示にします（role={}）", role, e);
            return false;
        }
    }

    /**
     * 就業事業所の選択肢（#1020）。有効（ACTIVE）なものだけを出し、
     * 現在選択中の行は無効化されていても過去契約の表示保持のため含める。
     */
    private List<OptionDto> workplaceOptions(Long customerId, Long currentWorkplaceId) {
        if (customerId == null) {
            return List.of();
        }
        return workplaceMapper.selectList(new LambdaQueryWrapper<Workplace>()
                        .eq(Workplace::getCustomerId, customerId)
                        .and(w -> w.eq(Workplace::getStatus, "ACTIVE")
                                .or(currentWorkplaceId != null,
                                        o -> o.eq(Workplace::getId, currentWorkplaceId)))
                        .orderByAsc(Workplace::getName))
                .stream()
                // 旧・組織単位名は付けない。組織単位は別の選択肢で選び、旧列は画面で直せないため。
                .map(w -> new OptionDto(w.getId(), w.getName()))
                .toList();
    }

    /**
     * 組織単位の選択肢（#1020）。契約顧客の就業事業所に属する有効な単位を出し、
     * 現在選択中の行は無効でも含める。画面は選択した事業所の単位だけに絞る。
     */
    private List<ContractComplianceProfileDetailDto.WorkplaceUnitOptionDto> workplaceUnitOptions(
            Long customerId, Long currentUnitId) {
        if (customerId == null) {
            return List.of();
        }
        List<Long> workplaceIds = workplaceMapper.selectList(new LambdaQueryWrapper<Workplace>()
                        .eq(Workplace::getCustomerId, customerId)
                        .select(Workplace::getId))
                .stream().map(Workplace::getId).toList();
        if (workplaceIds.isEmpty() && currentUnitId == null) {
            return List.of();
        }
        LambdaQueryWrapper<WorkplaceUnit> query = new LambdaQueryWrapper<WorkplaceUnit>()
                .orderByAsc(WorkplaceUnit::getName);
        if (workplaceIds.isEmpty()) {
            // 顧客の事業所が無い場合は現在選択中の行だけを残す（全件を出さない）
            query.eq(WorkplaceUnit::getId, currentUnitId);
        } else {
            query.and(w -> w.in(WorkplaceUnit::getWorkplaceId, workplaceIds)
                    .eq(WorkplaceUnit::getStatus, "ACTIVE")
                    .or(currentUnitId != null,
                            o -> o.eq(WorkplaceUnit::getId, currentUnitId)));
        }
        return workplaceUnitMapper.selectList(query)
                .stream()
                .map(u -> new ContractComplianceProfileDetailDto.WorkplaceUnitOptionDto(
                        u.getId(), u.getName(), u.getWorkplaceId()))
                .toList();
    }

    /** 派遣元事業所の選択肢（#1020）。契約の法人で使える有効なもの＋現在選択中（無効でも表示保持）。 */
    /** 事業報告の業務の分類の選択肢（最も新しい様式年度の分類。#1028）。 */
    private List<ContractComplianceProfileDetailDto.BusinessClassificationOptionDto>
            businessClassificationOptions() {
        if (businessClassificationMapper == null) {
            return List.of();
        }
        List<com.ses.entity.DispatchBusinessClassification> all =
                businessClassificationMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.DispatchBusinessClassification>()
                                .eq(com.ses.entity.DispatchBusinessClassification::getActiveFlag, 1)
                                .orderByDesc(com.ses.entity.DispatchBusinessClassification::getFormYear)
                                .orderByAsc(com.ses.entity.DispatchBusinessClassification::getSortOrder));
        if (all.isEmpty()) {
            return List.of();
        }
        int latest = all.get(0).getFormYear();
        return all.stream()
                .filter(c -> c.getFormYear() == latest)
                .map(c -> new ContractComplianceProfileDetailDto
                        .BusinessClassificationOptionDto(c.getCode(),
                        c.getCode() + " " + c.getName()))
                .toList();
    }

    private List<OptionDto> dispatchOfficeOptions(Long legalEntityId, Long currentOfficeId) {
        return dispatchOfficeMapper.selectList(new LambdaQueryWrapper<DispatchOffice>()
                        .and(w -> w.eq(DispatchOffice::getStatus, "ACTIVE")
                                .or(currentOfficeId != null,
                                        o -> o.eq(DispatchOffice::getId, currentOfficeId)))
                        .orderByAsc(DispatchOffice::getName))
                .stream()
                .filter(o -> o.getId().equals(currentOfficeId)
                        || com.ses.service.compliance.DispatchOfficeSelector.isUsable(o, legalEntityId))
                .map(o -> new OptionDto(o.getId(), o.getName()))
                .toList();
    }

    /** 保存時に派遣元事業所が未指定なら、契約の法人の既定（または使える唯一の1件）を入れる（#1020）。 */
    private void applyDefaultDispatchOffice(ContractComplianceProfileSaveDto dto, Contract contract) {
        if (dto.getDispatchOfficeId() != null) {
            return;
        }
        List<DispatchOffice> active = dispatchOfficeMapper.selectList(
                new LambdaQueryWrapper<DispatchOffice>()
                        .eq(DispatchOffice::getStatus, "ACTIVE")
                        .orderByAsc(DispatchOffice::getId));
        DispatchOffice office = com.ses.service.compliance.DispatchOfficeSelector
                .defaultOf(active, contract.getLegalEntityId());
        if (office != null) {
            dto.setDispatchOfficeId(office.getId());
        }
    }

    /** 顧客担当者の選択肢（#576）。契約顧客に属する担当者だけを氏名で出す。 */
    private List<OptionDto> customerContactOptions(Long customerId) {
        if (customerId == null) {
            return List.of();
        }
        return customerContactMapper.selectList(new LambdaQueryWrapper<com.ses.entity.CustomerContact>()
                        .eq(com.ses.entity.CustomerContact::getCustomerId, customerId)
                        .orderByAsc(com.ses.entity.CustomerContact::getName))
                .stream()
                .map(c -> new OptionDto(c.getId(), c.getName()
                        + (c.getDepartment() != null && !c.getDepartment().isBlank()
                                ? "（" + c.getDepartment() + "）" : "")))
                .toList();
    }

    /** 派遣元責任者の選択肢（#576）。有効な社内ユーザーを氏名で出す。 */
    private List<OptionDto> dispatchResponsibleUserOptions() {
        return sysUserMapper.selectList(new LambdaQueryWrapper<com.ses.entity.SysUser>()
                        .eq(com.ses.entity.SysUser::getStatus, 1)
                        .orderByAsc(com.ses.entity.SysUser::getRealName))
                .stream()
                .map(u -> new OptionDto(u.getId(),
                        u.getRealName() != null && !u.getRealName().isBlank() ? u.getRealName() : u.getUsername()))
                .toList();
    }

    /** 36協定の選択肢（#576）。規程名が無いため有効期間で区別する。 */
    private List<OptionDto> overtimeAgreementOptions() {
        return overtimeAgreementMapper.selectList(new LambdaQueryWrapper<com.ses.entity.OvertimeAgreement>()
                        .orderByDesc(com.ses.entity.OvertimeAgreement::getValidFrom))
                .stream()
                .map(a -> new OptionDto(a.getId(),
                        (a.getValidFrom() != null ? a.getValidFrom().toString() : "—")
                                + " – " + (a.getValidTo() != null ? a.getValidTo().toString() : "—")))
                .toList();
    }

    // ===== mask =====

    private String maskLevel(String role) {
        if ("営業".equals(role)) {
            return "LIMITED";
        }
        if ("マネージャー".equals(role)) {
            return "MASK";
        }
        return "FULL";
    }

    private boolean isMaskedRole(String role) {
        return "マネージャー".equals(role);
    }

    private void applyMask(ContractComplianceProfile profile, String role) {
        if ("マネージャー".equals(role)) {
            maskFields(profile, SENSITIVE_FIELDS);
            maskFields(profile, SERVER_MANAGED_FIELDS);
        } else if ("営業".equals(role)) {
            Set<String> allowed = new LinkedHashSet<>(P2_ALLOWED_FIELDS);
            for (String field : editableFields()) {
                // 休憩の複数入力はprofileの列ではなくdetail表で持つ。就業条件として営業にも見せる。
                if (!allowed.contains(field) && !"breakDetails".equals(field)) {
                    maskField(profile, field);
                }
            }
            maskFields(profile, SERVER_MANAGED_FIELDS);
        }
    }

    private void maskFields(ContractComplianceProfile profile, List<String> fields) {
        fields.forEach(field -> maskField(profile, field));
    }

    private void maskField(ContractComplianceProfile profile, String fieldName) {
        try {
            Field field = ContractComplianceProfile.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(profile, null);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new IllegalStateException("mask対象fieldがentityに存在しません: " + fieldName, e);
        }
    }

    // ===== 保存validation =====

    private JsonNode parse(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw BusinessException.of(400, "contract.compliance.invalidBody");
        }
        try {
            return objectMapper.readTree(rawBody);
        } catch (Exception e) {
            throw BusinessException.of(400, "contract.compliance.invalidBody");
        }
    }

    private void validate(ContractComplianceProfileSaveDto dto, Contract contract,
                          ContractComplianceProfile existing, boolean maskedRole) {
        // DB列長（VARCHAR/TEXT）を超える文字列は500ではなく項目名入りの400にする（#575）。
        // 上限は t_contract_compliance_profile の列定義に合わせ、TEXT列は10000文字を上限とする。
        requireLength(dto.getContractTypeDetail(), 50, "contract.compliance.tooLong.contractTypeDetail");
        requireLength(dto.getWorkDescription(), 10000, "contract.compliance.tooLong.workDescription");
        requireLength(dto.getStatutoryJobReference(), 200, "contract.compliance.tooLong.statutoryJobReference");
        requireLength(dto.getResponsibilityLevel(), 50, "contract.compliance.tooLong.responsibilityLevel");
        requireLength(dto.getResponsibilityDetail(), 10000, "contract.compliance.tooLong.responsibilityDetail");
        requireLength(dto.getCommandPersonDepartment(), 100, "contract.compliance.tooLong.commandPersonDepartment");
        requireLength(dto.getCommandPersonTitle(), 100, "contract.compliance.tooLong.commandPersonTitle");
        requireLength(dto.getCommandPersonName(), 100, "contract.compliance.tooLong.commandPersonName");
        requireLength(dto.getCommandPersonPhone(), 50, "contract.compliance.tooLong.commandPersonPhone");
        requireLength(dto.getClientResponsibleDepartment(), 100, "contract.compliance.tooLong.clientResponsibleDepartment");
        requireLength(dto.getClientResponsibleTitle(), 100, "contract.compliance.tooLong.clientResponsibleTitle");
        requireLength(dto.getClientResponsibleName(), 100, "contract.compliance.tooLong.clientResponsibleName");
        requireLength(dto.getClientResponsiblePhone(), 50, "contract.compliance.tooLong.clientResponsiblePhone");
        requireLength(dto.getDispatchResponsibleDepartment(), 100, "contract.compliance.tooLong.dispatchResponsibleDepartment");
        requireLength(dto.getDispatchResponsibleTitle(), 100, "contract.compliance.tooLong.dispatchResponsibleTitle");
        requireLength(dto.getDispatchResponsibleName(), 100, "contract.compliance.tooLong.dispatchResponsibleName");
        requireLength(dto.getDispatchResponsiblePhone(), 50, "contract.compliance.tooLong.dispatchResponsiblePhone");
        requireLength(dto.getWorkDayCode(), 30, "contract.compliance.tooLong.workDayCode");
        requireLength(dto.getHolidayCalendarCode(), 30, "contract.compliance.tooLong.holidayCalendarCode");
        requireLength(dto.getSafetyResponsibilityDetail(), 10000, "contract.compliance.tooLong.safetyResponsibilityDetail");
        requireLength(dto.getSafetyRuleReference(), 200, "contract.compliance.tooLong.safetyRuleReference");
        requireLength(dto.getBenefitsDetail(), 10000, "contract.compliance.tooLong.benefitsDetail");
        requireLength(dto.getTreatmentScheme(), 100, "contract.compliance.tooLong.treatmentScheme");
        requireLength(dto.getSourceComplaintContactDepartment(), 100, "contract.compliance.tooLong.sourceComplaintContactDepartment");
        requireLength(dto.getSourceComplaintContactTitle(), 100, "contract.compliance.tooLong.sourceComplaintContactTitle");
        requireLength(dto.getSourceComplaintContactName(), 100, "contract.compliance.tooLong.sourceComplaintContactName");
        requireLength(dto.getSourceComplaintContactPhone(), 50, "contract.compliance.tooLong.sourceComplaintContactPhone");
        requireLength(dto.getClientComplaintContactDepartment(), 100, "contract.compliance.tooLong.clientComplaintContactDepartment");
        requireLength(dto.getClientComplaintContactTitle(), 100, "contract.compliance.tooLong.clientComplaintContactTitle");
        requireLength(dto.getClientComplaintContactName(), 100, "contract.compliance.tooLong.clientComplaintContactName");
        requireLength(dto.getClientComplaintContactPhone(), 50, "contract.compliance.tooLong.clientComplaintContactPhone");
        requireLength(dto.getEmploymentStabilityPreference(), 10000, "contract.compliance.tooLong.employmentStabilityPreference");
        requireLength(dto.getLimitationExemptionType(), 50, "contract.compliance.tooLong.limitationExemptionType");
        requireLength(dto.getLimitationExemptionDetail(), 10000, "contract.compliance.tooLong.limitationExemptionDetail");
        requireLength(dto.getLimitationExemptionBasis(), 200, "contract.compliance.tooLong.limitationExemptionBasis");
        requireLength(dto.getDispatchFeeBasis(), 20, "contract.compliance.tooLong.dispatchFeeBasis");
        requireLength(dto.getDispatchFeeCurrency(), 3, "contract.compliance.tooLong.dispatchFeeCurrency");
        requireLength(dto.getSocialInsuranceProcedureIncompleteReason(), 10000, "contract.compliance.tooLong.socialInsuranceProcedureIncompleteReason");
        requireLength(dto.getHealthInsuranceStatus(), 20, "contract.compliance.tooLong.healthInsuranceStatus");
        requireLength(dto.getHealthInsuranceMissingReason(), 500, "contract.compliance.tooLong.healthInsuranceMissingReason");
        requireLength(dto.getPensionInsuranceStatus(), 20, "contract.compliance.tooLong.pensionInsuranceStatus");
        requireLength(dto.getPensionInsuranceMissingReason(), 500, "contract.compliance.tooLong.pensionInsuranceMissingReason");
        requireLength(dto.getEmploymentInsuranceStatus(), 20, "contract.compliance.tooLong.employmentInsuranceStatus");
        requireLength(dto.getEmploymentInsuranceMissingReason(), 500, "contract.compliance.tooLong.employmentInsuranceMissingReason");
        requireLength(dto.getComplaintHandlingDetail(), 10000, "contract.compliance.tooLong.complaintHandlingDetail");
        requireLength(dto.getContractTerminationStabilityDetail(), 10000, "contract.compliance.tooLong.contractTerminationStabilityDetail");
        requireLength(dto.getDisputePreventionDetail(), 10000, "contract.compliance.tooLong.disputePreventionDetail");
        requireLength(dto.getInstructionRoute(), 10000, "contract.compliance.tooLong.instructionRoute");
        requireLength(dto.getAcceptanceMethod(), 255, "contract.compliance.tooLong.acceptanceMethod");

        requireMinutes("contract.compliance.invalidWorkMinutes", dto.getWorkStartMinute());
        requireMinutes("contract.compliance.invalidWorkMinutes", dto.getWorkEndMinute());
        requireMinutes("contract.compliance.invalidBreakMinutes", dto.getBreakStartMinute());
        requireMinutes("contract.compliance.invalidBreakMinutes", dto.getBreakEndMinute());
        requireNonNegative("contract.compliance.invalidOvertime", dto.getOvertimeDailyLimit());
        requireNonNegative("contract.compliance.invalidOvertime", dto.getOvertimeMonthlyLimit());
        requireNonNegative("contract.compliance.invalidOvertime", dto.getOvertimeYearlyLimit());
        requireNonNegative("contract.compliance.invalidHeadcount", dto.getDispatchHeadcount());
        if (dto.getDispatchFeeAmount() != null && dto.getDispatchFeeAmount().signum() < 0) {
            throw BusinessException.of(400, "contract.compliance.invalidFee");
        }
        if (dto.getDispatchFeeAmount() != null) {
            // DECIMAL(14,2): 整数部12桁・小数部2桁を超えるとDBで溢れて500になるため400にする（#575）。
            java.math.BigDecimal fee = dto.getDispatchFeeAmount().stripTrailingZeros();
            int integerDigits = Math.max(0, fee.precision() - fee.scale());
            int fractionDigits = Math.max(0, fee.scale());
            if (integerDigits > 12 || fractionDigits > 2) {
                throw BusinessException.of(400, "contract.compliance.invalidFeeDigits");
            }
        }
        requireDateOrder("contract.compliance.invalidOvertimePeriod", dto.getOvertimePeriodFrom(), dto.getOvertimePeriodTo());
        requireDateOrder("contract.compliance.invalidExemptionPeriod", dto.getLimitationExemptionFrom(), dto.getLimitationExemptionTo());
        requireDateOrder("contract.compliance.invalidDispatchPeriod", dto.getDispatchPeriodStart(), dto.getDispatchPeriodEnd());
        requireFlag("contract.compliance.invalidFlag", dto.getStatutoryJobFlag());
        requireFlag("contract.compliance.invalidFlag", dto.getWorkSpanNextDayFlag());
        requireFlag("contract.compliance.invalidFlag", dto.getBenefitsProvidedFlag());
        requireFlag("contract.compliance.invalidFlag", dto.getAgreementTargetFlag());
        requireFlag("contract.compliance.invalidFlag", dto.getSubcontractAllowed());
        requireFlag("contract.compliance.invalidFlag", dto.getAgreementTargetOnlyFlag());
        requireFlag("contract.compliance.invalidFlag", dto.getIndefiniteOrOver60OnlyFlag());
        validateBreakDetails(dto);
        if (dto.getWorkplaceId() != null) {
            Workplace workplace = workplaceMapper.selectById(dto.getWorkplaceId());
            if (workplace == null) {
                throw BusinessException.of(400, "contract.compliance.invalidWorkplace");
            }
            if (contract.getCustomerId() != null && workplace.getCustomerId() != null
                    && !workplace.getCustomerId().equals(contract.getCustomerId())) {
                throw BusinessException.of(400, "contract.compliance.workplaceCustomerMismatch");
            }
        }
        if (dto.getWorkplaceUnitId() != null) {
            // 組織単位は選択した就業事業所の配下でなければならない（#1020）。
            if (dto.getWorkplaceId() == null) {
                throw BusinessException.of(400, "contract.compliance.invalidWorkplaceUnit");
            }
            WorkplaceUnit unit = workplaceUnitMapper.selectById(dto.getWorkplaceUnitId());
            if (unit == null) {
                throw BusinessException.of(400, "contract.compliance.invalidWorkplaceUnit");
            }
            if (!dto.getWorkplaceId().equals(unit.getWorkplaceId())) {
                throw BusinessException.of(400, "contract.compliance.workplaceUnitMismatch");
            }
        }
        if (dto.getDispatchOfficeId() != null) {
            DispatchOffice office = dispatchOfficeMapper.selectById(dto.getDispatchOfficeId());
            if (office == null) {
                throw BusinessException.of(400, "contract.compliance.invalidDispatchOffice");
            }
            if (!com.ses.service.compliance.DispatchOfficeSelector.isUsable(office, contract.getLegalEntityId())) {
                throw BusinessException.of(400, "contract.compliance.dispatchOfficeLegalEntityMismatch");
            }
        }
        if (dto.getBusinessClassificationCode() != null
                && !dto.getBusinessClassificationCode().isBlank()
                && businessClassificationMapper != null
                && businessClassificationMapper.selectCount(
                        new LambdaQueryWrapper<com.ses.entity.DispatchBusinessClassification>()
                                .eq(com.ses.entity.DispatchBusinessClassification::getCode,
                                        dto.getBusinessClassificationCode().trim())) == 0) {
            throw BusinessException.of(400, "contract.compliance.invalidBusinessClassification");
        }
        if (dto.getCommandPersonContactId() != null) {
            requireContactOfCustomer(dto.getCommandPersonContactId(), contract, "contract.compliance.invalidContact");
        }
        if (dto.getClientResponsibleContactId() != null) {
            requireContactOfCustomer(dto.getClientResponsibleContactId(), contract, "contract.compliance.invalidContact");
        }
        if (dto.getDispatchResponsibleUserId() != null && sysUserMapper.selectById(dto.getDispatchResponsibleUserId()) == null) {
            throw BusinessException.of(400, "contract.compliance.invalidUser");
        }
        if (!maskedRole) {
            validateTreatmentScheme(dto, contract, existing);
            // 保険3種は選択式（#1021）。masked role（マネージャー）は値を見られないため
            // 検証せず、現値をそのまま保持する（自由入力の既存値でも保存を止めない）。
            validateInsurance(dto.getHealthInsuranceStatus(), dto.getHealthInsuranceMissingReason(),
                    dto.getHealthInsuranceExpectedDate(), "health");
            validateInsurance(dto.getPensionInsuranceStatus(), dto.getPensionInsuranceMissingReason(),
                    dto.getPensionInsuranceExpectedDate(), "pension");
            validateInsurance(dto.getEmploymentInsuranceStatus(), dto.getEmploymentInsuranceMissingReason(),
                    dto.getEmploymentInsuranceExpectedDate(), "employment");
        }
        if (dto.getAgreementReferenceId() != null
                && overtimeAgreementMapper.selectById(dto.getAgreementReferenceId()) == null
                && (existing == null || !dto.getAgreementReferenceId().equals(existing.getAgreementReferenceId()))) {
            // 既存profileの現在値は、協定行が消えていても保存のたびに黙って消さない（#576）。
            throw BusinessException.of(400, "contract.compliance.invalidAgreement");
        }
    }

    /** 抵触日の計算結果。対象外の理由・数えた契約はFULL以外では伏せる。 */
    private com.ses.dto.compliance.LimitationAssessmentDto limitationAssessment(
            Contract contract, ContractComplianceProfile profile, String role) {
        if (limitationDateService == null || !"派遣".equals(contract.getContractType())) {
            return null;
        }
        com.ses.dto.compliance.LimitationAssessmentDto assessment =
                limitationDateService.assess(contract, profile);
        if (!"FULL".equals(maskLevel(role))) {
            assessment.setExemptionType(null);
            assessment.setExemptionLabel(null);
            assessment.setExemptionBasis(null);
            // 対象外になった日は60歳の誕生日を示すことがある（#1518）。
            assessment.setExemptFrom(null);
            assessment.setExemptDuringDispatch(false);
            assessment.setWorkplaceCountedContractIds(List.of());
            assessment.setOrganizationCountedContractIds(List.of());
        }
        return assessment;
    }

    /**
     * 対象外の選択式化（#1025）。無期・60歳以上は雇用条件・生年月日から自動で決め、
     * 手入力だけでは対象外にしない。他の理由は根拠の入力を必須にする。
     * 旧・自由入力の値は選び直しを求める（保険3種と同じ扱い）。
     * 前に自動で入った理由が今の判定と合わなくなったときは、拒まずに理由と根拠を空にする
     * （画面は保存済みの値をそのまま送るため、拒むと契約を保存し直せなくなる）。
     */
    private void normalizeLimitationExemption(ContractComplianceProfileSaveDto dto, Contract contract,
                                              ContractComplianceProfile existing) {
        String type = dto.getLimitationExemptionType();
        java.time.LocalDate dispatchStart = dto.getDispatchPeriodStart() != null
                ? dto.getDispatchPeriodStart() : contract.getStartDate();
        java.time.LocalDate dispatchEnd = dto.getDispatchPeriodEnd() != null
                ? dto.getDispatchPeriodEnd() : contract.getEndDate();
        com.ses.service.compliance.LimitationExemptionPeriods.AutomaticExemption automatic =
                limitationDateService == null ? null
                        : limitationDateService.automaticExemption(contract, dispatchStart, dispatchEnd,
                                java.time.LocalDate.now());
        if (automatic != null) {
            if (automatic.duringDispatch()) {
                // 派遣の途中で60歳・無期になった場合、画面が自動判定の理由をそのまま送り返したときだけ
                // 対象外になる前の期間に付いていた手入力の理由（有期プロジェクト等）と根拠を残す（#1518）。
                // 「対象外ではない」（空）で保存したときは手入力の理由を消し、別の手入力の理由では根拠を求める。
                if (type != null && !type.isBlank()) {
                    com.ses.service.compliance.LimitationExemptionType submitted =
                            com.ses.service.compliance.LimitationExemptionType.fromCode(type);
                    if (submitted == null) {
                        throw BusinessException.of(400, "contract.compliance.limitationExemption.reselectRequired");
                    }
                    if (!submitted.automatic()) {
                        if (dto.getLimitationExemptionBasis() == null
                                || dto.getLimitationExemptionBasis().isBlank()) {
                            throw BusinessException.of(400, "contract.compliance.limitationExemption.basisRequired");
                        }
                        return;
                    }
                    com.ses.service.compliance.LimitationExemptionType existingManual =
                            manualExemption(existing);
                    if (existingManual != null) {
                        dto.setLimitationExemptionType(existingManual.name());
                        dto.setLimitationExemptionBasis(existing.getLimitationExemptionBasis());
                        return;
                    }
                }
            }
            // 自動判定を正として保存する（画面の選択と食い違っても根拠のある値を残す）。
            dto.setLimitationExemptionType(automatic.type().name());
            dto.setLimitationExemptionBasis(automatic.basisJa());
            return;
        }
        com.ses.service.compliance.LimitationExemptionType stored = existing == null ? null
                : com.ses.service.compliance.LimitationExemptionType.fromCode(existing.getLimitationExemptionType());
        boolean staleAutomatic = stored != null && stored.automatic();
        if (type == null || type.isBlank() || (staleAutomatic && stored.name().equals(type))) {
            dto.setLimitationExemptionType(null);
            if (staleAutomatic) {
                dto.setLimitationExemptionBasis(null);
            }
            return;
        }
        com.ses.service.compliance.LimitationExemptionType selected =
                com.ses.service.compliance.LimitationExemptionType.fromCode(type);
        if (selected == null) {
            throw BusinessException.of(400, "contract.compliance.limitationExemption.reselectRequired");
        }
        if (selected.automatic()) {
            throw BusinessException.of(400, "contract.compliance.limitationExemption.automaticOnly");
        }
        if (dto.getLimitationExemptionBasis() == null || dto.getLimitationExemptionBasis().isBlank()) {
            throw BusinessException.of(400, "contract.compliance.limitationExemption.basisRequired");
        }
    }

    /** 保存済みの手入力の対象外の理由（根拠があるものだけ）。無期・60歳以上は自動判定のため対象外。 */
    private static com.ses.service.compliance.LimitationExemptionType manualExemption(
            ContractComplianceProfile profile) {
        com.ses.service.compliance.LimitationExemptionType stored = profile == null ? null
                : com.ses.service.compliance.LimitationExemptionType.fromCode(profile.getLimitationExemptionType());
        String basis = profile == null ? null : profile.getLimitationExemptionBasis();
        return stored == null || stored.automatic() || basis == null || basis.isBlank() ? null : stored;
    }

    /**
     * 待遇方式の選択式を検証する（#1026）。
     * - 選択肢に無い自由入力の既存値はそのまま保存できず、選び直しが要る
     * - 協定方式は有効な協定の選択が必須で、協定対象の印は「対象」でなければならない
     * - 均等・均衡方式・未選択では協定を選べず、協定対象の印も付けられない
     * - まだ始まっていない協定は新しい選択では選べない（基準日は {@link #agreementReferenceDate}）
     * - 期限切れ・無効な協定は新しい選択では選べない（既存の選択の保持は許し、指摘で知らせる）
     */
    private void validateTreatmentScheme(ContractComplianceProfileSaveDto dto, Contract contract,
                                         ContractComplianceProfile existing) {
        String scheme = dto.getTreatmentScheme();
        if (scheme != null && scheme.isBlank()) {
            scheme = null;
            dto.setTreatmentScheme(null);
        }
        if (scheme != null && !com.ses.service.compliance.TreatmentScheme.isKnown(scheme)) {
            throw BusinessException.of(400, "contract.compliance.treatmentScheme.reselectRequired");
        }
        boolean agreementTarget = Integer.valueOf(1).equals(dto.getAgreementTargetFlag());
        if (com.ses.service.compliance.TreatmentScheme.LABOR_AGREEMENT.equals(scheme)) {
            if (dto.getLaborAgreementId() == null) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.agreementRequired");
            }
            if (!agreementTarget) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.targetMismatch");
            }
            com.ses.entity.LaborAgreement agreement = laborAgreementMapper == null ? null
                    : laborAgreementMapper.selectById(dto.getLaborAgreementId());
            if (agreement == null) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.invalidAgreement");
            }
            boolean newlySelected = existing == null
                    || !dto.getLaborAgreementId().equals(existing.getLaborAgreementId());
            // #1095: 必須項目が不足する協定は新しく選べない（既存の選択の保持は許す）。
            if (newlySelected && !agreement.isComplete()) {
                throw BusinessException.of(400,
                        "contract.compliance.treatmentScheme.agreementIncomplete");
            }
            if (newlySelected && (!com.ses.entity.LaborAgreement.STATUS_ACTIVE.equals(agreement.getStatus())
                    || agreement.getValidTo() == null
                    || agreement.getValidTo().isBefore(LocalDate.now())
                    || (dto.getDispatchPeriodStart() != null
                    && agreement.getValidTo().isBefore(dto.getDispatchPeriodStart())))) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.agreementExpired");
            }
            if (newlySelected && agreement.getValidFrom() != null
                    && agreement.getValidFrom().isAfter(agreementReferenceDate(dto, contract))) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.agreementNotStarted");
            }
            if (dto.getDispatchOfficeId() != null && agreement.getDispatchOfficeId() != null
                    && !dto.getDispatchOfficeId().equals(agreement.getDispatchOfficeId())) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.officeMismatch");
            }
        } else {
            if (dto.getLaborAgreementId() != null || agreementTarget) {
                throw BusinessException.of(400, "contract.compliance.treatmentScheme.targetMismatch");
            }
        }
        assertAgreementTargetMatchesEmployment(dto, contract, agreementTarget);
    }

    /**
     * #1096: 契約の協定対象の印と、要員の雇用条件（派遣開始日に適用される行）の
     * 協定対象が食い違う保存を止める。雇用条件が未登録・印が未入力なら止めない。
     */
    private void assertAgreementTargetMatchesEmployment(ContractComplianceProfileSaveDto dto,
                                                        Contract contract,
                                                        boolean agreementTarget) {
        if (dispatchEmploymentMapper == null || contract == null
                || contract.getEngineerId() == null) {
            return;
        }
        LocalDate asOf = dto.getDispatchPeriodStart() != null
                ? dto.getDispatchPeriodStart()
                : contract.getStartDate() != null ? contract.getStartDate() : LocalDate.now();
        java.util.List<com.ses.entity.EngineerDispatchEmployment> rows =
                dispatchEmploymentMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.EngineerDispatchEmployment>()
                                .eq(com.ses.entity.EngineerDispatchEmployment::getEngineerId,
                                        contract.getEngineerId())
                                .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getValidFrom)
                                .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getId));
        com.ses.entity.EngineerDispatchEmployment applicable = null;
        for (com.ses.entity.EngineerDispatchEmployment row : rows) {
            if (row.getValidFrom() != null && !row.getValidFrom().isAfter(asOf)
                    && (row.getValidTo() == null || !row.getValidTo().isBefore(asOf))) {
                applicable = row;
                break;
            }
        }
        if (applicable == null) {
            applicable = rows.stream()
                    .filter(r -> r.getValidFrom() != null && !r.getValidFrom().isAfter(asOf))
                    .findFirst().orElse(null);
        }
        if (applicable == null || applicable.getAgreementTargetFlag() == null) {
            return;
        }
        boolean employmentTarget = Integer.valueOf(1).equals(applicable.getAgreementTargetFlag());
        if (employmentTarget != agreementTarget) {
            throw BusinessException.of(400,
                    "contract.compliance.treatmentScheme.agreementTargetEmploymentMismatch");
        }
    }

    /**
     * 協定が始まっているかを見る基準日。派遣の開始前なら派遣の開始日、派遣中なら今日。
     * 開始日だけで見ると、派遣の途中で更新した協定へ切り替えられなくなるため。
     */
    private static LocalDate agreementReferenceDate(ContractComplianceProfileSaveDto dto, Contract contract) {
        LocalDate start = dto.getDispatchPeriodStart() != null
                ? dto.getDispatchPeriodStart() : contract.getStartDate();
        LocalDate today = LocalDate.now();
        return start != null && start.isAfter(today) ? start : today;
    }

    /** マネージャーは方式と協定対象の印を見られるが、変えられない（#1026）。 */
    private void guardTreatmentUnchanged(JsonNode root, ContractComplianceProfileSaveDto dto,
                                         ContractComplianceProfile existing) {
        // 省略された項目は現値維持（#1194）。送られた場合だけ、現値と違う変更を403で断る。
        String currentScheme = existing == null ? null : existing.getTreatmentScheme();
        Integer currentFlag = existing == null ? null : existing.getAgreementTargetFlag();
        if ((root.has("treatmentScheme") && !Objects.equals(currentScheme, dto.getTreatmentScheme()))
                || (root.has("agreementTargetFlag") && !Objects.equals(currentFlag, dto.getAgreementTargetFlag()))) {
            throw BusinessException.of(403, "contract.compliance.sensitiveForbidden");
        }
    }

    /** 労使協定の選択肢（#1026）。有効期間内の有効な協定＋現在選択中（期限切れでも表示保持）。 */
    private List<OptionDto> laborAgreementOptions(Long currentAgreementId) {
        if (laborAgreementMapper == null) {
            return List.of();
        }
        LocalDate today = LocalDate.now();
        return laborAgreementMapper.selectList(new LambdaQueryWrapper<com.ses.entity.LaborAgreement>()
                        .orderByDesc(com.ses.entity.LaborAgreement::getValidTo))
                .stream()
                .filter(a -> (com.ses.entity.LaborAgreement.STATUS_ACTIVE.equals(a.getStatus())
                        && a.isComplete()
                        && a.getValidTo() != null && !a.getValidTo().isBefore(today))
                        || a.getId().equals(currentAgreementId))
                .map(a -> new OptionDto(a.getId(),
                        (a.getValidFrom() != null ? a.getValidFrom().toString() : "—")
                                + " – " + (a.getValidTo() != null ? a.getValidTo().toString() : "—")
                                + (a.getTargetScope() != null && !a.getTargetScope().isBlank()
                                ? "（" + a.getTargetScope() + "）" : "")))
                .toList();
    }

    private LocalDate laborAgreementValidTo(Long laborAgreementId) {
        if (laborAgreementId == null || laborAgreementMapper == null) {
            return null;
        }
        com.ses.entity.LaborAgreement agreement = laborAgreementMapper.selectById(laborAgreementId);
        return agreement == null ? null : agreement.getValidTo();
    }

    /**
     * 保険1種の提出有無を検証する（#1021）。項目名入りの400にするため、
     * 文言keyは保険ごとに分ける（差し込み値の項目名は安全化で消えるため）。
     * - 未提出: 理由と提出予定日が必須（加入義務が無い場合も未提出＋理由で書く）
     * - 選択肢に無い自由入力の既存値: そのまま保存できず、選び直しが要る
     * - 未入力のまま理由・予定日だけある: 提出有無の選択が要る
     */
    private void validateInsurance(String status, String missingReason, LocalDate expectedDate, String kind) {
        String prefix = "contract.compliance.insurance." + kind + ".";
        if (status == null || status.isBlank()) {
            if ((missingReason != null && !missingReason.isBlank()) || expectedDate != null) {
                throw BusinessException.of(400, prefix + "statusRequired");
            }
            return;
        }
        if (!com.ses.service.compliance.InsuranceSubmissionStatus.isKnown(status)) {
            throw BusinessException.of(400, prefix + "reselectRequired");
        }
        if (com.ses.service.compliance.InsuranceSubmissionStatus.NOT_SUBMITTED.equals(status)) {
            if (missingReason == null || missingReason.isBlank()) {
                throw BusinessException.of(400, prefix + "reasonRequired");
            }
            if (expectedDate == null) {
                throw BusinessException.of(400, prefix + "expectedDateRequired");
            }
        }
    }

    /** 提出済みに変えた保険の未提出理由・提出予定日は残さない（帳票へ古い理由を出さない）。 */
    private void normalizeInsurance(ContractComplianceProfileSaveDto dto) {
        if (com.ses.service.compliance.InsuranceSubmissionStatus.SUBMITTED.equals(dto.getHealthInsuranceStatus())) {
            dto.setHealthInsuranceMissingReason(null);
            dto.setHealthInsuranceExpectedDate(null);
        }
        if (com.ses.service.compliance.InsuranceSubmissionStatus.SUBMITTED.equals(dto.getPensionInsuranceStatus())) {
            dto.setPensionInsuranceMissingReason(null);
            dto.setPensionInsuranceExpectedDate(null);
        }
        if (com.ses.service.compliance.InsuranceSubmissionStatus.SUBMITTED.equals(dto.getEmploymentInsuranceStatus())) {
            dto.setEmploymentInsuranceMissingReason(null);
            dto.setEmploymentInsuranceExpectedDate(null);
        }
    }

    /** 顧客担当者IDの存在＋契約顧客との一致を検証する（cross-customer参照の防止、R12-P2-01）。 */
    private void requireContactOfCustomer(Long contactId, Contract contract, String errorKey) {
        com.ses.entity.CustomerContact contact = customerContactMapper.selectById(contactId);
        if (contact == null) {
            throw BusinessException.of(400, errorKey);
        }
        if (contract.getCustomerId() != null && contact.getCustomerId() != null
                && !contract.getCustomerId().equals(contact.getCustomerId())) {
            throw BusinessException.of(400, "contract.compliance.contactCustomerMismatch");
        }
    }

    private void requireLength(String value, int max, String key) {
        if (value != null && value.length() > max) {
            throw BusinessException.of(400, key);
        }
    }

    private void requireMinutes(String key, Integer value) {
        if (value != null && (value < 0 || value > 1439)) {
            throw BusinessException.of(400, key);
        }
    }

    private void requireNonNegative(String key, Integer value) {
        if (value != null && value < 0) {
            throw BusinessException.of(400, key);
        }
    }

    private void requireDateOrder(String key, LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw BusinessException.of(400, key);
        }
    }

    private void requireFlag(String key, Integer value) {
        if (value != null && value != 0 && value != 1) {
            throw BusinessException.of(400, key);
        }
    }

    /** masked roleがsensitive fieldを変更できないことを検証する（省略=現値維持、同値=OK、異なる値=reject）。 */
    private void guardSensitiveUnchanged(JsonNode root, ContractComplianceProfile existing) {
        for (String field : SENSITIVE_FIELDS) {
            if (!root.has(field)) {
                continue;
            }
            JsonNode node = root.get(field);
            Object current = existing == null ? null : readField(existing, field);
            String currentText = current == null ? null : String.valueOf(current);
            String payloadText = node.isNull() ? null : node.asText();
            if (!Objects.equals(currentText, payloadText)) {
                throw BusinessException.of(403, "contract.compliance.sensitiveForbidden");
            }
        }
    }

    private Object readField(ContractComplianceProfile profile, String fieldName) {
        try {
            Field field = ContractComplianceProfile.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(profile);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new IllegalStateException("fieldがentityに存在しません: " + fieldName, e);
        }
    }

    private void writeField(ContractComplianceProfile profile, String fieldName, Object value) {
        try {
            Field field = ContractComplianceProfile.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(profile, value);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new IllegalStateException("fieldがentityに存在しません: " + fieldName, e);
        }
    }

    private Map<String, Object> preserveSensitive(ContractComplianceProfile profile) {
        Map<String, Object> values = new java.util.HashMap<>();
        SENSITIVE_FIELDS.forEach(field -> values.put(field, readField(profile, field)));
        // 待遇方式・協定対象も省略時はDTOのnullで消さず現値を保持する（#1194）。
        values.put("treatmentScheme", profile.getTreatmentScheme());
        values.put("agreementTargetFlag", profile.getAgreementTargetFlag());
        return values;
    }

    private void restoreSensitive(ContractComplianceProfile profile, Map<String, Object> values) {
        values.forEach((field, value) -> writeField(profile, field, value));
    }


    // ===== 休憩（複数可、#1024） =====

    /** 現在の休憩（detail行の一式、無ければ旧1件の値、どちらも無ければ空）。 */
    private List<ContractComplianceProfileSaveDto.BreakDetailDto> breakDetails(
            Long contractId, ContractComplianceProfile profile) {
        List<com.ses.service.compliance.ComplianceBreaks.BreakTime> breaks =
                currentBreaks(contractId, profile);
        if (breaks == null) {
            return List.of();
        }
        return breaks.stream().map(breakTime -> {
            ContractComplianceProfileSaveDto.BreakDetailDto dto =
                    new ContractComplianceProfileSaveDto.BreakDetailDto();
            dto.setStartMinute(breakTime.startMinute());
            dto.setEndMinute(breakTime.endMinute());
            return dto;
        }).toList();
    }

    private List<com.ses.service.compliance.ComplianceBreaks.BreakTime> currentBreaks(
            Long contractId, ContractComplianceProfile profile) {
        if (breakDetailMapper != null) {
            List<com.ses.entity.ComplianceBreakDetail> rows = breakDetailMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceBreakDetail>()
                            .eq(com.ses.entity.ComplianceBreakDetail::getContractId, contractId)
                            .orderByAsc(com.ses.entity.ComplianceBreakDetail::getId));
            List<com.ses.service.compliance.ComplianceBreaks.BreakTime> current =
                    com.ses.service.compliance.ComplianceBreaks.currentFromDetails(
                            rows, profile == null ? null : profile.getWorkStartMinute());
            if (current != null) {
                return current;
            }
        }
        if (profile == null || profile.getBreakStartMinute() == null
                || profile.getBreakEndMinute() == null) {
            return null;
        }
        return com.ses.service.compliance.ComplianceBreaks.fromLegacy(
                profile.getBreakStartMinute(), profile.getBreakEndMinute());
    }

    /** 休憩の入力検証（件数・時刻・重なり）。 */
    private void validateBreakDetails(ContractComplianceProfileSaveDto dto) {
        List<ContractComplianceProfileSaveDto.BreakDetailDto> breaks = dto.getBreakDetails();
        if (breaks == null || breaks.size() > 6) {
            throw BusinessException.of(400, "contract.compliance.invalidBreakMinutes");
        }
        List<int[]> spans = new ArrayList<>();
        for (ContractComplianceProfileSaveDto.BreakDetailDto breakDetail : breaks) {
            if (breakDetail == null || breakDetail.getStartMinute() == null
                    || breakDetail.getEndMinute() == null) {
                throw BusinessException.of(400, "contract.compliance.invalidBreakMinutes");
            }
            requireMinutes("contract.compliance.invalidBreakMinutes", breakDetail.getStartMinute());
            requireMinutes("contract.compliance.invalidBreakMinutes", breakDetail.getEndMinute());
            int startOffset = com.ses.service.compliance.ComplianceBreaks.offsetMinute(
                    breakDetail.getStartMinute(), dto.getWorkStartMinute());
            int duration = new com.ses.service.compliance.ComplianceBreaks.BreakTime(
                    breakDetail.getStartMinute(), breakDetail.getEndMinute()).durationMinutes();
            if (duration <= 0 || duration > 720) {
                throw BusinessException.of(400, "contract.compliance.invalidBreakMinutes");
            }
            spans.add(new int[]{startOffset, startOffset + duration});
        }
        // 休憩は勤務時間（始業〜終業。翌日終業を含む）の中に収める（#1078）。
        // 勤務の外の休憩は法定帳票の就業条件になり、休憩を差し引く計算も狂うため保存で断る。
        // 始業・終業が未入力の間は判定できないので、両方入った保存で改めて確かめる。
        if (dto.getWorkStartMinute() != null && dto.getWorkEndMinute() != null) {
            int workSpan = Integer.valueOf(1).equals(dto.getWorkSpanNextDayFlag())
                    ? dto.getWorkEndMinute() + 1440 - dto.getWorkStartMinute()
                    : com.ses.service.compliance.ComplianceBreaks.offsetMinute(
                            dto.getWorkEndMinute(), dto.getWorkStartMinute());
            if (workSpan <= 0) {
                workSpan += 1440;
            }
            for (int[] span : spans) {
                if (span[0] < 0 || span[1] > workSpan) {
                    throw BusinessException.of(400, "contract.compliance.breakOutsideWork");
                }
            }
        }
        spans.sort(java.util.Comparator.comparingInt(span -> span[0]));
        for (int i = 1; i < spans.size(); i++) {
            if (spans.get(i)[0] < spans.get(i - 1)[1]) {
                throw BusinessException.of(400, "contract.compliance.breakOverlap");
            }
        }
    }

    /** 旧1件の列は最初の休憩にそろえる（既存の読み手を壊さない）。 */
    private void syncLegacyBreakColumns(ContractComplianceProfileSaveDto dto) {
        List<ContractComplianceProfileSaveDto.BreakDetailDto> breaks = dto.getBreakDetails();
        if (breaks == null || breaks.isEmpty()) {
            dto.setBreakStartMinute(null);
            dto.setBreakEndMinute(null);
        } else {
            dto.setBreakStartMinute(breaks.get(0).getStartMinute());
            dto.setBreakEndMinute(breaks.get(0).getEndMinute());
        }
    }

    /**
     * 休憩を append-only の detail行へ書く。現在の一式と同じなら書かない。
     * 空にした場合は取消の一式を書き、「休憩なし」の明示として残す。
     */
    private void saveBreakDetails(Contract contract, ContractComplianceProfileSaveDto dto) {
        if (breakDetailMapper == null) {
            return;
        }
        List<com.ses.service.compliance.ComplianceBreaks.BreakTime> next = dto.getBreakDetails()
                .stream()
                .map(b -> new com.ses.service.compliance.ComplianceBreaks.BreakTime(
                        b.getStartMinute(), b.getEndMinute()))
                .toList();
        ContractComplianceProfile saved = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contract.getId()));
        List<com.ses.service.compliance.ComplianceBreaks.BreakTime> current =
                currentBreaks(contract.getId(), saved);
        if (next.equals(current == null ? List.of() : current)
                && (current != null || next.isEmpty())) {
            // 旧1件の値と同じ、または未入力のまま空なら行を増やさない。
            // ただし旧1件からの一式化は、次回以降の比較相手をdetail行にするため書く。
            if (current != null && hasBreakDetailRows(contract.getId())) {
                return;
            }
            if (next.isEmpty()) {
                return;
            }
        }
        String setId = java.util.UUID.randomUUID().toString();
        boolean first = !hasBreakDetailRows(contract.getId());
        String supersedes = latestBreakEventId(contract.getId());
        java.time.LocalDateTime occurredAt = java.time.LocalDateTime.now();
        if (next.isEmpty()) {
            // 取消の一式（元の1件目を写す）。現在値が無い場合はここへ来ない。
            com.ses.service.compliance.ComplianceBreaks.BreakTime previous = current.get(0);
            insertBreakRow(contract, dto, setId, 1, previous, "CANCELLED", supersedes, occurredAt);
            return;
        }
        for (int i = 0; i < next.size(); i++) {
            insertBreakRow(contract, dto, setId, i + 1, next.get(i),
                    first ? "CREATED" : "CORRECTED", supersedes, occurredAt);
        }
    }

    private boolean hasBreakDetailRows(Long contractId) {
        return breakDetailMapper.selectCount(
                new LambdaQueryWrapper<com.ses.entity.ComplianceBreakDetail>()
                        .eq(com.ses.entity.ComplianceBreakDetail::getContractId, contractId)) > 0;
    }

    private String latestBreakEventId(Long contractId) {
        List<com.ses.entity.ComplianceBreakDetail> rows = breakDetailMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.ComplianceBreakDetail>()
                        .eq(com.ses.entity.ComplianceBreakDetail::getContractId, contractId)
                        .orderByDesc(com.ses.entity.ComplianceBreakDetail::getId)
                        .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0).getEventId();
    }

    private void insertBreakRow(Contract contract, ContractComplianceProfileSaveDto dto,
                                String setId, int breakNo,
                                com.ses.service.compliance.ComplianceBreaks.BreakTime breakTime,
                                String eventType, String supersedes,
                                java.time.LocalDateTime occurredAt) {
        com.ses.entity.ComplianceBreakDetail row = new com.ses.entity.ComplianceBreakDetail();
        row.setTenantId("default");
        row.setContractId(contract.getId());
        row.setEventId(setId + "-" + breakNo);
        row.setEventType(eventType);
        row.setSupersedesEventId(supersedes);
        if (!"CREATED".equals(eventType)) {
            row.setCorrectionReason("契約詳細の休憩入力（#1024）");
        }
        row.setActorUserId(SecurityUtils.currentUserId());
        row.setOccurredAt(occurredAt);
        row.setEffectiveFrom(dto.getDispatchPeriodStart());
        row.setEffectiveTo(dto.getDispatchPeriodEnd());
        row.setBreakNo(breakNo);
        int startOffset = com.ses.service.compliance.ComplianceBreaks.offsetMinute(
                breakTime.startMinute(), dto.getWorkStartMinute());
        row.setStartOffsetMinute(startOffset);
        row.setEndOffsetMinute(startOffset + breakTime.durationMinutes());
        breakDetailMapper.insert(row);
    }

    /** 派遣元事業所ごとの既定文（管理者・HRだけ）。既定文は空のことがある。 */
    private Map<Long, ContractComplianceProfileDetailDto.OfficeDefaultTextsDto>
            dispatchOfficeDefaultTexts() {
        Map<Long, ContractComplianceProfileDetailDto.OfficeDefaultTextsDto> result =
                new java.util.LinkedHashMap<>();
        for (DispatchOffice office : dispatchOfficeMapper.selectList(
                new LambdaQueryWrapper<DispatchOffice>().orderByAsc(DispatchOffice::getId))) {
            result.put(office.getId(),
                    new ContractComplianceProfileDetailDto.OfficeDefaultTextsDto(
                            office.getDefaultComplaintHandlingDetail(),
                            office.getDefaultContractTerminationStabilityDetail(),
                            office.getDefaultDisputePreventionDetail()));
        }
        return result;
    }

    // ===== 共通 =====

    private ContractComplianceProfile copy(ContractComplianceProfile source) {
        ContractComplianceProfile target = new ContractComplianceProfile();
        BeanUtils.copyProperties(source, target);
        return target;
    }

    /** 保存DTOの全編集可能field名（version以外）。SaveDtoのfield定義と同期する。 */
    private List<String> editableFields() {
        return Arrays.stream(ContractComplianceProfileSaveDto.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .map(Field::getName)
                .filter(name -> !"version".equals(name))
                .toList();
    }
}
