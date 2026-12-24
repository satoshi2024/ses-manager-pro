package com.ses.service.compliance;

import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.Customer;
import com.ses.entity.DispatchOffice;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ComplianceSnapshotOperationMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractComplianceSnapshotMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.IssuerProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1020 HK-01: snapshotの再利用判定は印字する値全部を含む。
 * 会社名・事業所住所・組織単位名・代表者を変えると新版になり、
 * 何も変えなければ増えず、発行済みsnapshotは書き換わらない。
 */
class ComplianceSnapshotWriterTest {

    private final ContractComplianceProfileMapper profileMapper = mock(ContractComplianceProfileMapper.class);
    private final ContractComplianceSnapshotMapper snapshotMapper = mock(ContractComplianceSnapshotMapper.class);
    private final ComplianceSnapshotOperationMapper operationMapper = mock(ComplianceSnapshotOperationMapper.class);
    private final WorkplaceMapper workplaceMapper = mock(WorkplaceMapper.class);
    private final WorkplaceUnitMapper workplaceUnitMapper = mock(WorkplaceUnitMapper.class);
    private final DispatchOfficeMapper dispatchOfficeMapper = mock(DispatchOfficeMapper.class);
    private final CustomerMapper customerMapper = mock(CustomerMapper.class);
    private final IssuerProfileService issuerProfileService = mock(IssuerProfileService.class);

    private final ComplianceSnapshotWriter writer = new ComplianceSnapshotWriter(
            profileMapper, snapshotMapper, operationMapper, workplaceMapper,
            workplaceUnitMapper, dispatchOfficeMapper, customerMapper, issuerProfileService);

    private final AtomicReference<ContractComplianceSnapshot> latest = new AtomicReference<>();
    private final AtomicReference<IssuerSnapshot> issuer = new AtomicReference<>();
    private Customer customer;
    private Workplace workplace;
    private WorkplaceUnit unit;
    private DispatchOffice office;
    private Contract contract;
    private ContractComplianceProfile profile;

    @BeforeEach
    void setUp() {
        contract = new Contract();
        contract.setId(1L);
        contract.setContractNo("C-100");
        contract.setCustomerId(10L);
        contract.setLegalEntityId(5L);

        profile = new ContractComplianceProfile();
        profile.setId(100L);
        profile.setContractId(1L);
        profile.setWorkplaceId(20L);
        profile.setWorkplaceUnitId(30L);
        profile.setDispatchOfficeId(40L);
        profile.setVersion(0);

        customer = new Customer();
        customer.setId(10L);
        customer.setCompanyName("派遣先株式会社");

        workplace = new Workplace();
        workplace.setId(20L);
        workplace.setCustomerId(10L);
        workplace.setName("本社事業所");
        workplace.setAddress("東京都千代田区2-2-2");
        workplace.setPhone("03-0000-0001");
        workplace.setOrganizationUnit("旧組織単位");

        unit = new WorkplaceUnit();
        unit.setId(30L);
        unit.setWorkplaceId(20L);
        unit.setName("開発第一部");
        unit.setHeadTitle("部長");
        unit.setPhone("03-0000-0002");
        unit.setStatus("ACTIVE");

        office = new DispatchOffice();
        office.setId(40L);
        office.setName("東京事業所");
        office.setAddress("東京都港区3-3-3");
        office.setPhone("03-0000-0003");
        office.setLicenseNumber("派13-000000");
        office.setStatus("ACTIVE");

        issuer.set(issuer("派遣元株式会社", "代表取締役 山田"));

        when(issuerProfileService.resolve(any(), any())).thenAnswer(inv -> issuer.get());
        when(customerMapper.selectById(10L)).thenAnswer(inv -> customer);
        when(workplaceMapper.selectById(20L)).thenAnswer(inv -> workplace);
        when(workplaceUnitMapper.selectById(30L)).thenAnswer(inv -> unit);
        when(dispatchOfficeMapper.selectById(40L)).thenAnswer(inv -> office);
        when(snapshotMapper.selectList(any())).thenAnswer(inv ->
                latest.get() == null ? List.of() : List.of(latest.get()));
        when(snapshotMapper.insert(any(ContractComplianceSnapshot.class))).thenAnswer(inv -> {
            ContractComplianceSnapshot snapshot = inv.getArgument(0);
            snapshot.setId(1000L + snapshot.getSnapshotVersion());
            latest.set(snapshot);
            return 1;
        });
        when(operationMapper.insert(any(com.ses.entity.ComplianceSnapshotOperation.class))).thenReturn(1);
        when(profileMapper.updateById(any(ContractComplianceProfile.class))).thenReturn(1);
    }

    private IssuerSnapshot issuer(String name, String representative) {
        return new IssuerSnapshot(5L, name, "100-0001", "東京都千代田区1-1-1", null,
                null, null, null, representative, null,
                null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void 印字値を固定し無変更ではsnapshotが増えない() {
        ContractComplianceSnapshot first = writer.ensureSnapshot(contract, profile);
        assertThat(first.getSnapshotVersion()).isEqualTo(1);
        assertThat(first.getPartyName()).isEqualTo("派遣元株式会社");
        assertThat(first.getPartyRepresentative()).isEqualTo("代表取締役 山田");
        assertThat(first.getDispatchOfficeName()).isEqualTo("東京事業所");
        assertThat(first.getDispatchLicenseNumber()).isEqualTo("派13-000000");
        assertThat(first.getCustomerName()).isEqualTo("派遣先株式会社");
        assertThat(first.getOrganizationUnit()).isEqualTo("開発第一部");
        assertThat(first.getOrganizationHeadTitle()).isEqualTo("部長");
        assertThat(first.getOrganizationUnitPhone()).isEqualTo("03-0000-0002");
        assertThat(first.getWorkplaceDepartment()).isEqualTo("開発第一部");

        ContractComplianceSnapshot again = writer.ensureSnapshot(contract, profile);
        assertThat(again).isSameAs(first);
        verify(snapshotMapper, times(1)).insert(any(ContractComplianceSnapshot.class));
    }

    @Test
    void 個別契約書との差異と比較相手が変わってもsnapshotの内容hashは変わらない() {
        // #1089: 差異と比較相手のsnapshot IDをhashに入れると、個別契約書を
        // 交付するたびに比較相手が自分自身へ進み、内容が同じでも毎回
        // 新しいsnapshotと交付記録が増える。
        ComplianceSnapshotWriter.PrintedValues base = writer.resolvePrintedValues(contract, profile);
        ComplianceSnapshotWriter.PrintedValues afterDelivery = new ComplianceSnapshotWriter.PrintedValues(
                base.partyName(), base.partyAddress(), base.partyRepresentative(),
                base.dispatchOfficeName(), base.dispatchOfficeAddress(),
                base.dispatchOfficePhone(), base.dispatchLicenseNumber(),
                base.customerName(), base.workplaceName(), base.workplaceAddress(),
                base.workplacePhone(), base.organizationUnit(), base.organizationHeadTitle(),
                base.organizationUnitPhone(), base.laborAgreementValidTo(),
                base.workplaceLimitationDate(), base.organizationLimitationDate(),
                base.limitationExemptionType(), base.limitationExemptionBasis(),
                base.limitationAssessed(), base.contractNo(), base.contractDate(),
                base.breakDetailsSnapshot(), "なし", "999");

        assertThat(writer.snapshotHash(profile, afterDelivery))
                .isEqualTo(writer.snapshotHash(profile, base));
    }

    @Test
    void 会社名変更で新版になり発行済みsnapshotは変わらない() {
        ContractComplianceSnapshot first = writer.ensureSnapshot(contract, profile);
        issuer.set(issuer("新派遣元株式会社", "代表取締役 山田"));

        ContractComplianceSnapshot second = writer.ensureSnapshot(contract, profile);
        assertThat(second.getSnapshotVersion()).isEqualTo(2);
        assertThat(second.getPartyName()).isEqualTo("新派遣元株式会社");
        assertThat(first.getPartyName()).isEqualTo("派遣元株式会社");
    }

    @Test
    void 派遣元事業所住所と許可番号の変更で新版になる() {
        writer.ensureSnapshot(contract, profile);
        office.setAddress("東京都港区9-9-9");
        assertThat(writer.ensureSnapshot(contract, profile).getSnapshotVersion()).isEqualTo(2);

        office.setLicenseNumber("派13-111111");
        ContractComplianceSnapshot third = writer.ensureSnapshot(contract, profile);
        assertThat(third.getSnapshotVersion()).isEqualTo(3);
        assertThat(third.getDispatchLicenseNumber()).isEqualTo("派13-111111");
    }

    @Test
    void 組織単位名と代表者の変更で新版になる() {
        writer.ensureSnapshot(contract, profile);
        unit.setName("開発第二部");
        assertThat(writer.ensureSnapshot(contract, profile).getSnapshotVersion()).isEqualTo(2);

        issuer.set(issuer("派遣元株式会社", "代表取締役 佐藤"));
        assertThat(writer.ensureSnapshot(contract, profile).getSnapshotVersion()).isEqualTo(3);
    }

    @Test
    void 派遣先会社名と就業事業所住所の変更で新版になる() {
        writer.ensureSnapshot(contract, profile);
        customer.setCompanyName("新派遣先株式会社");
        assertThat(writer.ensureSnapshot(contract, profile).getSnapshotVersion()).isEqualTo(2);

        workplace.setAddress("東京都千代田区8-8-8");
        assertThat(writer.ensureSnapshot(contract, profile).getSnapshotVersion()).isEqualTo(3);
    }

    @Test
    void 事業所未選択で有効な派遣元事業所が1件だけなら既定として使う() {
        profile.setDispatchOfficeId(null);
        when(dispatchOfficeMapper.selectList(any())).thenReturn(List.of(office));

        ContractComplianceSnapshot snapshot = writer.ensureSnapshot(contract, profile);
        assertThat(snapshot.getDispatchOfficeName()).isEqualTo("東京事業所");
        assertThat(snapshot.getDispatchLicenseNumber()).isEqualTo("派13-000000");
    }

    @Test
    void 契約と違う法人の事業所は未選択でも選択済みでも印字しない() {
        office.setLegalEntityId(99L);
        when(dispatchOfficeMapper.selectList(any())).thenReturn(List.of(office));

        assertThat(writer.resolvePrintedValues(contract, profile).dispatchLicenseNumber()).isNull();
        profile.setDispatchOfficeId(null);
        assertThat(writer.resolvePrintedValues(contract, profile).dispatchOfficeName()).isNull();

        // 同じ法人なら使う
        office.setLegalEntityId(5L);
        assertThat(writer.resolvePrintedValues(contract, profile).dispatchOfficeName()).isEqualTo("東京事業所");
    }

    @Test
    void 有効な事業所が複数なら同じ法人の既定を使い既定が無ければ選ばない() {
        profile.setDispatchOfficeId(null);
        DispatchOffice shared = office(41L, null, 1);
        DispatchOffice sameA = office(42L, 5L, 0);
        DispatchOffice sameB = office(43L, 5L, 1);
        DispatchOffice other = office(44L, 99L, 1);
        when(dispatchOfficeMapper.selectList(any())).thenReturn(List.of(shared, sameA, sameB, other));
        assertThat(writer.resolvePrintedValues(contract, profile).dispatchOfficeName()).isEqualTo("事業所43");

        sameB.setDefaultFlag(0);
        assertThat(writer.resolvePrintedValues(contract, profile).dispatchOfficeName()).isNull();

        // 同じ法人の事業所が無ければ、法人未設定の既定を使う
        when(dispatchOfficeMapper.selectList(any())).thenReturn(List.of(shared, office(45L, null, 0), other));
        assertThat(writer.resolvePrintedValues(contract, profile).dispatchOfficeName()).isEqualTo("事業所41");
    }

    private DispatchOffice office(Long id, Long legalEntityId, int defaultFlag) {
        DispatchOffice result = new DispatchOffice();
        result.setId(id);
        result.setLegalEntityId(legalEntityId);
        result.setName("事業所" + id);
        result.setDefaultFlag(defaultFlag);
        result.setStatus("ACTIVE");
        return result;
    }
}
