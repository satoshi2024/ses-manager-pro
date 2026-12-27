package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.dispatch.LaborAgreementDto;
import com.ses.dto.dispatch.LaborAgreementSaveRequest;
import com.ses.dto.dispatch.LaborAgreementWageCheckDto;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.DispatchOffice;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.LaborAgreement;
import com.ses.entity.LaborAgreementWageCheck;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractComplianceSnapshotMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.LaborAgreementMapper;
import com.ses.mapper.LaborAgreementWageCheckMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DocumentService;
import com.ses.service.LaborAgreementService;
import com.ses.service.NotificationService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.compliance.LaborAgreementWageYear;
import com.ses.service.compliance.TreatmentAccess;
import com.ses.service.compliance.TreatmentDocumentRegistrar;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 労使協定台帳の実装（#1026）。
 *
 * <p>権限: 管理者とHRだけが読み書きできる（menu・action権限の層と重ねて
 * serviceでもroleを確かめる）。有効期間の終わりから3年は削除できない。
 * 一般賃金は年度ごとの確認の記録で管理し、今の年度の確認が済んでいなければ注意を出す
 * （#1519。金額の自動比較はしない）。
 * 終わる90・60・30日前にHRへ通知し、dedupe keyで同じ段階の再通知を防ぐ。</p>
 */
@Service
@RequiredArgsConstructor
public class LaborAgreementServiceImpl implements LaborAgreementService {

    /** 終了前通知の段階（日数）。 */
    static final List<Integer> EXPIRY_NOTICE_DAYS = List.of(90, 60, 30);

    private final LaborAgreementMapper laborAgreementMapper;
    private final DispatchOfficeMapper dispatchOfficeMapper;
    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;
    private final TreatmentDocumentRegistrar documentRegistrar;
    private final ComplianceTenantResolver tenantResolver;
    private final DocumentService documentService;
    private final ContractComplianceProfileMapper profileMapper;
    private final ContractComplianceSnapshotMapper snapshotMapper;
    private final EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    private final LaborAgreementWageCheckMapper wageCheckMapper;

    @Override
    public List<LaborAgreementDto> listAgreements() {
        TreatmentAccess.assertAdminOrHr();
        List<LaborAgreement> agreements = laborAgreementMapper.selectList(
                new LambdaQueryWrapper<LaborAgreement>()
                        .eq(LaborAgreement::getTenantId, tenantId())
                        .orderByDesc(LaborAgreement::getValidTo)
                        .orderByDesc(LaborAgreement::getId));
        Map<Long, String> officeNames = dispatchOfficeMapper.selectList(
                        new LambdaQueryWrapper<DispatchOffice>()
                                .eq(DispatchOffice::getTenantId, tenantId()))
                .stream().collect(Collectors.toMap(DispatchOffice::getId, DispatchOffice::getName, (a, b) -> a));
        LocalDate today = LocalDate.now();
        List<LaborAgreementWageCheck> checks = agreements.isEmpty() ? List.of()
                : wageChecksOf(agreements.stream().map(LaborAgreement::getId).toList());
        Map<Long, String> confirmers = confirmerNames(checks);
        return agreements.stream().map(a -> toDto(a, officeNames, today, checks, confirmers)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborAgreementDto createAgreement(LaborAgreementSaveRequest request) {
        TreatmentAccess.assertAdminOrHr();
        // 保存の二度押しで同じ協定が2件できないよう、事業所ごとに登録を直列にする（#1121）。
        // 後の重複確認が先の登録を見落とさないよう、他の読取りより先にlockする。
        if (request.getDispatchOfficeId() != null) {
            dispatchOfficeMapper.lockById(tenantId(), request.getDispatchOfficeId());
        }
        validate(request);
        // 登録時に有効期間の開始日が属する年度より先の年度を入れると、翌年度の確認が不要になるため止める（#1519）。
        if (request.getGeneralWageFiscalYear() != null && request.getValidFrom() != null
                && request.getGeneralWageFiscalYear() > TreatmentAccess.currentFiscalYear(request.getValidFrom())) {
            throw BusinessException.of(400, "laborAgreement.error.futureFiscalYear");
        }
        // #1095: 中身の無い協定を登録させない（消すにも3年かかるため入口で止める）。
        requireComplete(request);
        LaborAgreement agreement = new LaborAgreement();
        agreement.setTenantId(tenantId());
        applyRequest(agreement, request);
        assertNoDuplicateAgreement(agreement, null);
        // #1519: 締結したときの年度は登録時に固定する（編集では進めない）。
        agreement.setConcludedWageFiscalYear(agreement.getGeneralWageFiscalYear());
        agreement.setVersion(0);
        laborAgreementMapper.insert(agreement);
        return toDto(laborAgreementMapper.selectById(agreement.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborAgreementDto updateAgreement(Long id, LaborAgreementSaveRequest request) {
        TreatmentAccess.assertAdminOrHr();
        if (request.getDispatchOfficeId() != null) {
            dispatchOfficeMapper.lockById(tenantId(), request.getDispatchOfficeId());
        }
        LaborAgreement agreement = requireAgreement(id);
        if (request.getVersion() == null || !request.getVersion().equals(agreement.getVersion())) {
            throw BusinessException.of(409, "laborAgreement.error.versionConflict");
        }
        validate(request);
        // #1095: 完成済みの協定を編集で未完成には戻せない。既に未完成の旧行は
        // 完成させる編集と、末日変更等の部分更新を許す（選べない状態は続く）。
        if (agreement.isComplete()) {
            requireComplete(request);
        }
        LocalDate previousValidTo = agreement.getValidTo();
        // 末日を早めると3年の保存（30条の4）を外せるため、協定書の登録後や使った後は拒む。
        if (previousValidTo != null && request.getValidTo() != null
                && request.getValidTo().isBefore(previousValidTo)
                && (agreement.getDocumentId() != null || isUsed(agreement.getId())
                || wageChecksOf(List.of(agreement.getId())).stream()
                        .anyMatch(check -> check.getDocumentId() != null))) {
            throw BusinessException.of(400, "laborAgreement.error.validToShortened");
        }
        Long previousOfficeId = agreement.getDispatchOfficeId();
        String previousScope = emptyToNull(agreement.getTargetScope());
        LocalDate previousValidFrom = agreement.getValidFrom();
        applyRequest(agreement, request);
        // 重複を決める項目を変えたときだけ調べる。以前から重複している行も、他の項目は直せるようにする。
        if (!java.util.Objects.equals(previousOfficeId, agreement.getDispatchOfficeId())
                || !java.util.Objects.equals(previousScope, agreement.getTargetScope())
                || !java.util.Objects.equals(previousValidFrom, agreement.getValidFrom())
                || !java.util.Objects.equals(previousValidTo, agreement.getValidTo())) {
            assertNoDuplicateAgreement(agreement, agreement.getId());
        }
        if (laborAgreementMapper.updateById(agreement) == 0) {
            throw BusinessException.of(409, "laborAgreement.error.versionConflict");
        }
        // 末日を延ばしたら、登録済みの協定書の保存期限も「末日＋3年」へ延ばす。
        if (agreement.getDocumentId() != null && previousValidTo != null
                && agreement.getValidTo() != null && agreement.getValidTo().isAfter(previousValidTo)) {
            documentService.extendRetention(agreement.getDocumentId(), agreement.getValidTo());
        }
        // 年度ごとの確認書も協定書と同じ保存期限にそろえる（#1519）。
        if (previousValidTo != null && agreement.getValidTo() != null
                && agreement.getValidTo().isAfter(previousValidTo)) {
            wageChecksOf(List.of(agreement.getId())).stream()
                    .map(LaborAgreementWageCheck::getDocumentId).filter(java.util.Objects::nonNull)
                    .forEach(documentId -> documentService.extendRetention(documentId, agreement.getValidTo()));
        }
        return toDto(laborAgreementMapper.selectById(agreement.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteAgreement(Long id) {
        TreatmentAccess.assertAdminOrHr();
        LaborAgreement agreement = requireAgreement(id);
        // 有効期間の終わりから3年は保存する義務があるため消せない（30条の4）。
        if (!isDeletable(agreement, LocalDate.now())) {
            throw BusinessException.of(400, "laborAgreement.error.retentionNotExpired");
        }
        laborAgreementMapper.deleteById(agreement.getId());
        // t_labor_agreement_wage_check は追記専用のため削除しない。親の協定を論理削除すれば一覧・点検・通知の対象から外れ、
        // 確認書PDFの保存期限は文書台帳（t_document）と TreatmentFileReferenceProvider で管理される（#1519）。
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborAgreementDto uploadAgreementFile(Long id, MultipartFile file) {
        TreatmentAccess.assertAdminOrHr();
        LaborAgreement agreement = requireAgreement(id);
        // 保存期限の起算は有効期間の末日。種別の保存3年と合わせて
        // 「有効期間の終わりから3年」になる。
        TreatmentDocumentRegistrar.Registered registered = documentRegistrar.register(
                "LABOR_AGREEMENT", "INTERNAL", "労使協定書",
                agreement.getValidTo(), null, null, file);
        agreement.setDocumentId(registered.documentId());
        agreement.setAgreementFileName(registered.fileName());
        if (laborAgreementMapper.updateById(agreement) == 0) {
            throw BusinessException.of(409, "laborAgreement.error.versionConflict");
        }
        return toDto(laborAgreementMapper.selectById(agreement.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborAgreementDto recordWageCheck(Long id, Integer fiscalYear, LocalDate confirmedDate,
                                             String result, MultipartFile file) {
        TreatmentAccess.assertAdminOrHr();
        LaborAgreement agreement = requireAgreement(id);
        // 有効期間にかからない年度の確認は、その協定の確認にならない。
        if (fiscalYear == null || agreement.getValidFrom() == null || agreement.getValidTo() == null
                || fiscalYear < TreatmentAccess.currentFiscalYear(agreement.getValidFrom())
                || fiscalYear > TreatmentAccess.currentFiscalYear(agreement.getValidTo())) {
            throw BusinessException.of(400, "laborAgreement.wageCheck.error.invalidFiscalYear");
        }
        if (confirmedDate == null || confirmedDate.isAfter(LocalDate.now())) {
            throw BusinessException.of(400, "laborAgreement.wageCheck.error.invalidConfirmedDate");
        }
        if (!LaborAgreementWageCheck.RESULT_EQUAL_OR_ABOVE.equals(result)
                && !LaborAgreementWageCheck.RESULT_BELOW.equals(result)) {
            throw BusinessException.of(400, "laborAgreement.wageCheck.error.invalidResult");
        }
        LaborAgreementWageCheck check = new LaborAgreementWageCheck();
        check.setTenantId(tenantId());
        check.setLaborAgreementId(agreement.getId());
        check.setFiscalYear(fiscalYear);
        check.setConfirmedDate(confirmedDate);
        check.setConfirmedBy(SecurityUtils.currentUserId());
        check.setResult(result);
        if (file != null && !file.isEmpty()) {
            // 協定書と同じ種別・同じ起算（有効期間の末日）で入れ、保存期限をそろえる。
            TreatmentDocumentRegistrar.Registered registered = documentRegistrar.register(
                    "LABOR_AGREEMENT", "INTERNAL", "一般賃金の確認書（" + fiscalYear + "年度）",
                    agreement.getValidTo(), null, null, file);
            check.setDocumentId(registered.documentId());
            check.setFileName(registered.fileName());
        }
        wageCheckMapper.insert(check);
        return toDto(agreement);
    }

    @Override
    public int notifyWageYearChecks(LocalDate today) {
        LocalDate base = today == null ? LocalDate.now() : today;
        LocalDate april1 = LaborAgreementWageYear.nextApril1(base);
        long days = ChronoUnit.DAYS.between(base, april1);
        Integer stage = noticeStage(days);
        if (stage == null) {
            return 0;
        }
        int nextYear = april1.getYear();
        List<LaborAgreement> agreements = laborAgreementMapper.selectList(
                        new LambdaQueryWrapper<LaborAgreement>()
                                .eq(LaborAgreement::getTenantId, tenantId())
                                .eq(LaborAgreement::getStatus, LaborAgreement.STATUS_ACTIVE)
                                .lt(LaborAgreement::getValidFrom, april1)
                                .ge(LaborAgreement::getValidTo, april1)).stream()
                .filter(a -> LaborAgreementWageYear.spansNextApril1(a, base)).toList();
        if (agreements.isEmpty()) {
            return 0;
        }
        List<LaborAgreementWageCheck> checks =
                wageChecksOf(agreements.stream().map(LaborAgreement::getId).toList());
        List<SysUser> recipients = activeHrUsers();
        int sent = 0;
        for (LaborAgreement agreement : agreements) {
            LaborAgreementWageYear.Status status =
                    LaborAgreementWageYear.statusOf(agreement, checks, nextYear);
            if (status == LaborAgreementWageYear.Status.CONFIRMED) {
                continue;
            }
            String officeName = officeNameOf(agreement);
            // 下回る協定は、新しい一般賃金が適用される4月1日の前日（3月31日）までに締結し直す。
            boolean below = status == LaborAgreementWageYear.Status.BELOW;
            LocalDate dueDate = below ? april1.minusDays(1) : april1;
            String key = "notification.msg.LABOR_AGREEMENT_WAGE_CHECK"
                    + (below ? ".below" : "")
                    + (officeName == null ? "" : ".withOffice");
            String message = "[\"" + key + "\", "
                    + (officeName == null ? "" : "\"" + escapeJson(officeName) + "\", ")
                    + "\"" + nextYear + "\", \"" + dueDate + "\", \""
                    + ChronoUnit.DAYS.between(base, dueDate) + "\"]";
            String dedupeKey = "LABOR_AGREEMENT_WAGE_CHECK:" + agreement.getId() + ":" + stage
                    + ":" + nextYear;
            for (SysUser user : recipients) {
                notificationService.publishToUser(user.getId(), "LABOR_AGREEMENT_WAGE_CHECK",
                        "労使協定の一般賃金の確認が必要です", message,
                        NotificationLinks.DISPATCH_MANAGEMENT, dedupeKey, "dispatch-management");
                sent++;
            }
        }
        return sent;
    }

    @Override
    public int notifyExpiringAgreements(LocalDate today) {
        LocalDate base = today == null ? LocalDate.now() : today;
        List<LaborAgreement> agreements = laborAgreementMapper.selectList(
                new LambdaQueryWrapper<LaborAgreement>()
                        .eq(LaborAgreement::getTenantId, tenantId())
                        .eq(LaborAgreement::getStatus, LaborAgreement.STATUS_ACTIVE)
                        .ge(LaborAgreement::getValidTo, base)
                        .le(LaborAgreement::getValidTo, base.plusDays(90)));
        if (agreements.isEmpty()) {
            return 0;
        }
        List<SysUser> recipients = activeHrUsers();
        int sent = 0;
        for (LaborAgreement agreement : agreements) {
            long days = ChronoUnit.DAYS.between(base, agreement.getValidTo());
            Integer stage = noticeStage(days);
            if (stage == null) {
                continue;
            }
            String dedupeKey = "LABOR_AGREEMENT_EXPIRY:" + agreement.getId() + ":" + stage
                    + ":" + agreement.getValidTo();
            // #1216: どの事業所の協定か分かるよう事業所名を入れる。事業所が付いていない
            // 協定・事業所を解決できない場合は従来文言のまま（保存済み旧通知も読めるよう
            // 旧keyは残し、事業所名入りの新keyを別に持つ）。
            String officeName = officeNameOf(agreement);
            String message = officeName == null
                    ? "[\"notification.msg.LABOR_AGREEMENT_EXPIRY\", \""
                            + agreement.getValidTo() + "\", \"" + days + "\"]"
                    : "[\"notification.msg.LABOR_AGREEMENT_EXPIRY.withOffice\", \""
                            + escapeJson(officeName) + "\", \"" + agreement.getValidTo()
                            + "\", \"" + days + "\"]";
            for (SysUser user : recipients) {
                notificationService.publishToUser(user.getId(), "LABOR_AGREEMENT_EXPIRY",
                        "労使協定の有効期間の終わりが近づいています", message,
                        NotificationLinks.DISPATCH_MANAGEMENT, dedupeKey, "dispatch-management");
                sent++;
            }
        }
        return sent;
    }

    private List<SysUser> activeHrUsers() {
        return sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId())
                .eq(SysUser::getRole, StatusConstants.ROLE_HR)
                .eq(SysUser::getStatus, 1));
    }

    /** 段階をまたいだ日（通知生成が止まっていた等）でも、最も近い段階で1回だけ知らせる。段階の前はnull。 */
    private static Integer noticeStage(long days) {
        return EXPIRY_NOTICE_DAYS.stream().filter(d -> days <= d).min(Integer::compareTo).orElse(null);
    }

    private List<LaborAgreementWageCheck> wageChecksOf(List<Long> agreementIds) {
        return wageCheckMapper.selectList(new LambdaQueryWrapper<LaborAgreementWageCheck>()
                .eq(LaborAgreementWageCheck::getTenantId, tenantId())
                .in(LaborAgreementWageCheck::getLaborAgreementId, agreementIds)
                .orderByDesc(LaborAgreementWageCheck::getId));
    }

    private Map<Long, String> confirmerNames(List<LaborAgreementWageCheck> checks) {
        List<Long> userIds = checks.stream().map(LaborAgreementWageCheck::getConfirmedBy)
                .filter(java.util.Objects::nonNull).distinct().toList();
        return userIds.isEmpty() ? Map.of()
                : sysUserMapper.selectBatchIds(userIds).stream().filter(u -> u.getRealName() != null)
                .collect(Collectors.toMap(SysUser::getId, SysUser::getRealName, (a, b) -> a));
    }

    /** 協定に付いた事業所名（#1216）。未設定・解決不可はnull。 */
    private String officeNameOf(LaborAgreement agreement) {
        if (agreement.getDispatchOfficeId() == null) {
            return null;
        }
        DispatchOffice office = dispatchOfficeMapper.selectOne(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .eq(DispatchOffice::getId, agreement.getDispatchOfficeId()));
        return office == null || !StringUtils.hasText(office.getName()) ? null : office.getName();
    }

    /** 通知本文のJSON配列へ自由文を埋めるための最小エスケープ。 */
    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }

    /** 有効期間の終わりから3年経った協定だけ削除できる。 */
    static boolean isDeletable(LaborAgreement agreement, LocalDate today) {
        return agreement.getValidTo() != null
                && !today.isBefore(agreement.getValidTo().plusYears(3));
    }

    /** 契約のprofile・固定済みsnapshot・要員の雇用条件のどれかで使ったか。 */
    private boolean isUsed(Long agreementId) {
        return profileMapper.selectCount(new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getLaborAgreementId, agreementId)) > 0
                || snapshotMapper.selectCount(new LambdaQueryWrapper<ContractComplianceSnapshot>()
                        .eq(ContractComplianceSnapshot::getLaborAgreementId, agreementId)) > 0
                || dispatchEmploymentMapper.selectCount(new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getLaborAgreementId, agreementId)) > 0;
    }

    /** #1095: 必須項目を項目名入りの400で知らせる。 */
    private void requireComplete(LaborAgreementSaveRequest request) {
        if (!StringUtils.hasText(request.getTargetScope())) {
            throw BusinessException.of(400, "laborAgreement.validation.targetScopeRequired");
        }
        if (!StringUtils.hasText(request.getCounterpartyName())) {
            throw BusinessException.of(400, "laborAgreement.validation.counterpartyNameRequired");
        }
        if (request.getConcludedDate() == null) {
            throw BusinessException.of(400, "laborAgreement.validation.concludedDateRequired");
        }
        if (request.getNotifiedDate() == null) {
            throw BusinessException.of(400, "laborAgreement.validation.notifiedDateRequired");
        }
        if (!StringUtils.hasText(request.getNotificationMethod())) {
            throw BusinessException.of(400, "laborAgreement.validation.notificationMethodRequired");
        }
    }

    private void validate(LaborAgreementSaveRequest request) {
        if (request.getValidFrom() != null && request.getValidTo() != null
                && request.getValidFrom().isAfter(request.getValidTo())) {
            throw BusinessException.of(400, "laborAgreement.error.periodOrder");
        }
        if (request.getDispatchOfficeId() != null) {
            DispatchOffice office = dispatchOfficeMapper.selectOne(new LambdaQueryWrapper<DispatchOffice>()
                    .eq(DispatchOffice::getTenantId, tenantId())
                    .eq(DispatchOffice::getId, request.getDispatchOfficeId()));
            if (office == null) {
                throw BusinessException.of(400, "laborAgreement.error.invalidOffice");
            }
        }
        if (request.getGeneralWageFiscalYear() != null
                && (request.getGeneralWageFiscalYear() < 2000 || request.getGeneralWageFiscalYear() > 2100)) {
            throw BusinessException.of(400, "laborAgreement.error.invalidFiscalYear");
        }
    }

    private void applyRequest(LaborAgreement agreement, LaborAgreementSaveRequest request) {
        agreement.setDispatchOfficeId(request.getDispatchOfficeId());
        agreement.setTargetScope(emptyToNull(request.getTargetScope()));
        agreement.setValidFrom(request.getValidFrom());
        agreement.setValidTo(request.getValidTo());
        agreement.setCounterpartyType(request.getCounterpartyType());
        agreement.setCounterpartyName(emptyToNull(request.getCounterpartyName()));
        agreement.setConcludedDate(request.getConcludedDate());
        agreement.setNotifiedDate(request.getNotifiedDate());
        agreement.setNotificationMethod(emptyToNull(request.getNotificationMethod()));
        agreement.setGeneralWageFiscalYear(request.getGeneralWageFiscalYear());
        agreement.setStatus(StringUtils.hasText(request.getStatus())
                ? request.getStatus() : LaborAgreement.STATUS_ACTIVE);
    }

    /** 事業所・対象範囲・有効期間が同じ協定が既にあれば止める（対象範囲の違う協定は並べられる）。 */
    private void assertNoDuplicateAgreement(LaborAgreement agreement, Long selfId) {
        boolean duplicated = laborAgreementMapper.selectList(new LambdaQueryWrapper<LaborAgreement>()
                        .eq(LaborAgreement::getTenantId, agreement.getTenantId())
                        .eq(LaborAgreement::getDispatchOfficeId, agreement.getDispatchOfficeId())
                        .eq(LaborAgreement::getValidFrom, agreement.getValidFrom())
                        .eq(LaborAgreement::getValidTo, agreement.getValidTo()))
                .stream().filter(existing -> !existing.getId().equals(selfId))
                .anyMatch(existing -> java.util.Objects.equals(
                        emptyToNull(existing.getTargetScope()), agreement.getTargetScope()));
        if (duplicated) {
            throw BusinessException.of(409, "laborAgreement.error.duplicate");
        }
    }

    private LaborAgreement requireAgreement(Long id) {
        LaborAgreement agreement = id == null ? null
                : laborAgreementMapper.selectOne(new LambdaQueryWrapper<LaborAgreement>()
                        .eq(LaborAgreement::getTenantId, tenantId())
                        .eq(LaborAgreement::getId, id));
        if (agreement == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return agreement;
    }

    private LaborAgreementDto toDto(LaborAgreement agreement) {
        List<LaborAgreementWageCheck> checks = wageChecksOf(List.of(agreement.getId()));
        return toDto(agreement, null, LocalDate.now(), checks, confirmerNames(checks));
    }

    private LaborAgreementDto toDto(LaborAgreement agreement, Map<Long, String> officeNames, LocalDate today,
                                    List<LaborAgreementWageCheck> checks, Map<Long, String> confirmers) {
        LaborAgreementDto dto = new LaborAgreementDto();
        BeanUtils.copyProperties(agreement, dto);
        if (agreement.getDispatchOfficeId() != null) {
            String name = officeNames == null ? null : officeNames.get(agreement.getDispatchOfficeId());
            if (name == null && officeNames == null) {
                DispatchOffice office = dispatchOfficeMapper.selectById(agreement.getDispatchOfficeId());
                name = office == null ? null : office.getName();
            }
            dto.setDispatchOfficeName(name);
        }
        dto.setDaysToExpiry(agreement.getValidTo() == null ? null
                : ChronoUnit.DAYS.between(today, agreement.getValidTo()));
        if (agreement.getValidFrom() != null && !agreement.getValidFrom().isAfter(today)
                && agreement.getValidTo() != null && !agreement.getValidTo().isBefore(today)) {
            LaborAgreementWageYear.Status current = LaborAgreementWageYear.statusOf(
                    agreement, checks, TreatmentAccess.currentFiscalYear(today));
            dto.setCurrentWageStatus(current.name());
            dto.setGeneralWageYearStale(current != LaborAgreementWageYear.Status.CONFIRMED);
        }
        if (LaborAgreementWageYear.spansNextApril1(agreement, today)) {
            int nextYear = LaborAgreementWageYear.nextApril1(today).getYear();
            dto.setNextWageFiscalYear(nextYear);
            dto.setNextWageStatus(LaborAgreementWageYear.statusOf(agreement, checks, nextYear).name());
        }
        dto.setWageChecks(checks.stream()
                .filter(check -> agreement.getId().equals(check.getLaborAgreementId()))
                .map(check -> toWageCheckDto(check, confirmers)).toList());
        dto.setDeletable(isDeletable(agreement, today));
        dto.setComplete(agreement.isComplete());
        return dto;
    }

    private static LaborAgreementWageCheckDto toWageCheckDto(LaborAgreementWageCheck check,
                                                             Map<Long, String> confirmers) {
        LaborAgreementWageCheckDto dto = new LaborAgreementWageCheckDto();
        BeanUtils.copyProperties(check, dto);
        dto.setConfirmedByName(check.getConfirmedBy() == null ? null : confirmers.get(check.getConfirmedBy()));
        return dto;
    }

    private static String emptyToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }
}
