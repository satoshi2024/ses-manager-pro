package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.common.OptionDto;
import com.ses.dto.dispatch.DispatchOfficeSaveRequest;
import com.ses.entity.DispatchOffice;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.service.DispatchOfficeService;
import com.ses.service.IssuerProfileService;
import com.ses.service.compliance.ComplianceTenantResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;

/**
 * 派遣元事業所マスタの実装（#1020）。
 *
 * <p>権限: 管理者とHRだけが読み書きできる。マネージャー・営業・要員は403
 * （menu・action権限の層と重ねて、serviceでもroleを確かめる）。</p>
 *
 * <p>既定の事業所は同一法人（{@code legal_entity_id} がNULL同士も同一とみなす）で1件だけ。
 * 既定に設定したら同じtransactionで他の既定を落とす。明示指定を尊重し、
 * 既定が無い状態も、最初の1件を自動で既定にしないことも仕様どおり許す。</p>
 */
@Service
@RequiredArgsConstructor
public class DispatchOfficeServiceImpl implements DispatchOfficeService {

    private static final java.util.regex.Pattern LICENSE_NUMBER =
            java.util.regex.Pattern.compile("(派|般)\\d{2}-\\d{6}");

    static final String STATUS_ACTIVE = "ACTIVE";
    static final String STATUS_INACTIVE = "INACTIVE";
    /** 事業所の登録・変更を直列にするための行。法人が未設定でも必ずある、派遣の設定行（V249）を使う。 */
    static final String OFFICE_LOCK_CONFIG_KEY = "dispatch.margin.fee-tax-included";

    private final DispatchOfficeMapper dispatchOfficeMapper;
    private final ComplianceTenantResolver tenantResolver;
    private final IssuerProfileService issuerProfileService;
    private final com.ses.mapper.SystemConfigMapper systemConfigMapper;

    @Override
    public List<DispatchOffice> listOffices() {
        assertAdminOrHr();
        return dispatchOfficeMapper.selectList(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .orderByAsc(DispatchOffice::getLegalEntityId)
                .orderByDesc(DispatchOffice::getDefaultFlag)
                .orderByAsc(DispatchOffice::getName)
                .orderByAsc(DispatchOffice::getId));
    }

    @Override
    public List<OptionDto> listLegalEntities() {
        assertAdminOrHr();
        return issuerProfileService.list().stream()
                .map(p -> new OptionDto(p.getLegalEntityId(), p.getLegalName()))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchOffice createOffice(DispatchOfficeSaveRequest request) {
        assertAdminOrHr();
        lockOfficeRegistration();
        DispatchOffice office = new DispatchOffice();
        office.setTenantId(tenantId());
        assertLegalEntity(request.getLegalEntityId(), null);
        applyRequest(office, request, false);
        office.setLicenseNumber(normalizeLicenseNumber(office.getLicenseNumber(), null));
        assertNoDuplicateOffice(office, null);
        office.setVersion(0);
        dispatchOfficeMapper.insert(office);
        if (Integer.valueOf(1).equals(office.getDefaultFlag())) {
            clearOtherDefaults(office);
        }
        return dispatchOfficeMapper.selectById(office.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchOffice updateOffice(Long id, DispatchOfficeSaveRequest request) {
        assertAdminOrHr();
        lockOfficeRegistration();
        DispatchOffice office = requireOffice(id);
        // versionが無い・古い保存は上書きせず409にする（先に保存した人の変更を守る）。
        if (request.getVersion() == null || !request.getVersion().equals(office.getVersion())) {
            throw BusinessException.of(409, "dispatchMgmt.error.versionConflict");
        }
        assertLegalEntity(request.getLegalEntityId(), office.getLegalEntityId());
        String previousName = office.getName();
        Long previousLegalEntityId = office.getLegalEntityId();
        String previousLicenseNumber = office.getLicenseNumber();
        applyRequest(office, request, true);
        office.setLicenseNumber(normalizeLicenseNumber(office.getLicenseNumber(), previousLicenseNumber));
        // 名前か法人を変えたときだけ調べる。以前から重複している行も、他の項目は直せるようにする。
        if (!Objects.equals(previousName, office.getName())
                || !Objects.equals(previousLegalEntityId, office.getLegalEntityId())) {
            assertNoDuplicateOffice(office, office.getId());
        }
        if (dispatchOfficeMapper.updateById(office) == 0) {
            throw BusinessException.of(409, "dispatchMgmt.error.versionConflict");
        }
        if (Integer.valueOf(1).equals(office.getDefaultFlag())) {
            clearOtherDefaults(office);
        }
        return dispatchOfficeMapper.selectById(office.getId());
    }

    /**
     * 許可番号は「派13-123456」（都道府県の2桁と6桁。旧い一般派遣の「般」も可）だけを受け付ける（#1817）。
     * 全角で入力された番号は半角にそろえて返す。
     * 以前から別の形で入っている行も、番号を変えない限りほかの項目の変更と無効化はできる。
     */
    private static String normalizeLicenseNumber(String licenseNumber, String previous) {
        if (licenseNumber == null || licenseNumber.isBlank() || licenseNumber.equals(previous)) {
            return licenseNumber;
        }
        String normalized = java.text.Normalizer.normalize(licenseNumber, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\\u2010-\\u2015\\u2212\\u30FC]", "-").replaceAll("\\s", "");
        if (!LICENSE_NUMBER.matcher(normalized).matches()) {
            throw BusinessException.of(400, "dispatchMgmt.validation.licenseNumberFormat");
        }
        return normalized;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteOffice(Long id, Integer version) {
        assertAdminOrHr();
        DispatchOffice office = requireOffice(id);
        if (version == null || !version.equals(office.getVersion())) {
            throw BusinessException.of(409, "dispatchMgmt.error.versionConflict");
        }
        // 契約のprofileが使っている事業所は消せない。理由を返し、無効化で対応してもらう。
        if (dispatchOfficeMapper.countProfileUsage(tenantId(), office.getId()) > 0) {
            throw BusinessException.of(409, "dispatchMgmt.error.officeInUse");
        }
        // 確認の後に他の人が保存した場合も消さないよう、versionを条件に付ける。
        if (dispatchOfficeMapper.delete(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getId, office.getId())
                .eq(DispatchOffice::getVersion, version)) == 0) {
            throw BusinessException.of(409, "dispatchMgmt.error.versionConflict");
        }
    }

    /**
     * 同時の登録・変更で同じ事業所が2件できないよう直列にする（#1121）。
     * 後の重複確認が先の登録を見落とさないよう、他の読取りより先に呼ぶ。
     */
    private void lockOfficeRegistration() {
        systemConfigMapper.selectByIdForUpdate(OFFICE_LOCK_CONFIG_KEY);
    }

    /** 同じ法人に同じ名前の事業所が既にあれば止める（selfIdは変更中の自分自身）。 */
    private void assertNoDuplicateOffice(DispatchOffice office, Long selfId) {
        LambdaQueryWrapper<DispatchOffice> wrapper = new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, office.getTenantId())
                .eq(DispatchOffice::getName, office.getName())
                .ne(selfId != null, DispatchOffice::getId, selfId);
        if (office.getLegalEntityId() == null) {
            wrapper.isNull(DispatchOffice::getLegalEntityId);
        } else {
            wrapper.eq(DispatchOffice::getLegalEntityId, office.getLegalEntityId());
        }
        Long count = dispatchOfficeMapper.selectCount(wrapper);
        if (count != null && count > 0) {
            throw BusinessException.of(409, "dispatchMgmt.error.duplicateOffice");
        }
    }

    /** 法人は登録済みの発行法人だけを受け付ける。変えていない今の値は、プロフィールが無くても残せる。 */
    private void assertLegalEntity(Long requested, Long current) {
        if (requested == null || Objects.equals(requested, current)) {
            return;
        }
        if (issuerProfileService.list().stream().noneMatch(p -> requested.equals(p.getLegalEntityId()))) {
            throw BusinessException.of(400, "dispatchMgmt.validation.legalEntityNotFound");
        }
    }

    /** 管理者・HR以外は403。group割当の有無やmenu設定に左右されない最終防衛。 */
    private void assertAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private DispatchOffice requireOffice(Long id) {
        if (id == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        DispatchOffice office = dispatchOfficeMapper.selectOne(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .eq(DispatchOffice::getId, id));
        if (office == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return office;
    }

    /**
     * 入力をentityへ写す。任意項目の空白はNULLにし、値の無い法定項目を推測で埋めない。
     * 既定flag未指定は、登録時は既定にせず、変更時は今の値を保つ。
     */
    private void applyRequest(DispatchOffice office, DispatchOfficeSaveRequest request, boolean update) {
        office.setLegalEntityId(request.getLegalEntityId());
        office.setName(request.getName() == null ? null : request.getName().trim());
        office.setAddress(trimToNull(request.getAddress()));
        office.setPhone(trimToNull(request.getPhone()));
        office.setLicenseNumber(trimToNull(request.getLicenseNumber()));
        office.setLicenseValidTo(request.getLicenseValidTo());
        office.setFiscalYearEndMonth(request.getFiscalYearEndMonth());
        office.setDefaultComplaintHandlingDetail(trimToNull(request.getDefaultComplaintHandlingDetail()));
        office.setDefaultContractTerminationStabilityDetail(
                trimToNull(request.getDefaultContractTerminationStabilityDetail()));
        office.setDefaultDisputePreventionDetail(trimToNull(request.getDefaultDisputePreventionDetail()));
        if (request.getDefaultFlag() != null) {
            office.setDefaultFlag(Boolean.TRUE.equals(request.getDefaultFlag()) ? 1 : 0);
        } else if (!update) {
            office.setDefaultFlag(0);
        }
        office.setStatus(StringUtils.hasText(request.getStatus()) ? request.getStatus() : STATUS_ACTIVE);
    }

    /**
     * 同一法人（NULL同士も同一）の他の既定を落とす。落とした行のversionも進め、
     * その行を開いたままの古い画面からの保存が409になるようにする。
     */
    private void clearOtherDefaults(DispatchOffice office) {
        LambdaUpdateWrapper<DispatchOffice> wrapper = new LambdaUpdateWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .eq(DispatchOffice::getDefaultFlag, 1)
                .ne(DispatchOffice::getId, office.getId())
                .set(DispatchOffice::getDefaultFlag, 0)
                .setSql("version = version + 1");
        if (office.getLegalEntityId() == null) {
            wrapper.isNull(DispatchOffice::getLegalEntityId);
        } else {
            wrapper.eq(DispatchOffice::getLegalEntityId, office.getLegalEntityId());
        }
        dispatchOfficeMapper.update(null, wrapper);
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }
}
