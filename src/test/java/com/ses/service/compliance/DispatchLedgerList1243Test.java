package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Customer;
import com.ses.entity.DispatchOffice;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.mapper.CareerConsultingHistoryMapper;
import com.ses.mapper.ComplianceComplaintHistoryMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.EmploymentStabilityHistoryMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.TrainingHistoryMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.ContractService;
import com.ses.service.impl.ComplianceDocumentServiceImpl;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

/**
 * #1243 台帳一覧のN+1・ページ送り・絞り込み。
 *
 * <p>mapperをmockし、契約件数を増やしてもmapper呼び出し回数（＝SQL本数）が
 * 増えないこと、ページ送りと無期／有期・期間の絞り込み、管理者・HR以外は
 * 403で何も読まないことを固定する。値はすべて架空。</p>
 */
class DispatchLedgerList1243Test {

    @BeforeAll
    static void initTableInfo() {
        // Spring・MyBatisを起動しない単体試験のため、lambda cacheを明示的に作る（#1487）。
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Contract.class);
        TableInfoHelper.initTableInfo(assistant, ContractComplianceProfile.class);
        TableInfoHelper.initTableInfo(assistant, EngineerDispatchEmployment.class);
        TableInfoHelper.initTableInfo(assistant, DocumentDelivery.class);
        TableInfoHelper.initTableInfo(assistant, Engineer.class);
        TableInfoHelper.initTableInfo(assistant, Customer.class);
        TableInfoHelper.initTableInfo(assistant, DispatchOffice.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.ComplianceComplaintHistory.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.TrainingHistory.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.CareerConsultingHistory.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.EmploymentStabilityHistory.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.WorkRecord.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.WorkRecordDaily.class);
    }

    private final ContractService contractService = mock(ContractService.class);
    private final ContractComplianceProfileMapper profileMapper =
            mock(ContractComplianceProfileMapper.class);
    private final DocumentDeliveryMapper deliveryMapper = mock(DocumentDeliveryMapper.class);
    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private final CustomerMapper customerMapper = mock(CustomerMapper.class);
    private final DispatchOfficeMapper dispatchOfficeMapper = mock(DispatchOfficeMapper.class);
    private final EngineerDispatchEmploymentMapper employmentMapper =
            mock(EngineerDispatchEmploymentMapper.class);
    private final ComplianceSnapshotWriter snapshotWriter = mock(ComplianceSnapshotWriter.class);
    private final DataScopeService dataScopeService = mock(DataScopeService.class);
    private final ComplianceTenantResolver tenantResolver = mock(ComplianceTenantResolver.class);
    private final ComplianceComplaintHistoryMapper complaintMapper =
            mock(ComplianceComplaintHistoryMapper.class);
    private final TrainingHistoryMapper trainingMapper = mock(TrainingHistoryMapper.class);
    private final CareerConsultingHistoryMapper consultingMapper =
            mock(CareerConsultingHistoryMapper.class);
    private final EmploymentStabilityHistoryMapper stabilityMapper =
            mock(EmploymentStabilityHistoryMapper.class);
    private final WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
    private final WorkRecordDailyMapper workRecordDailyMapper = mock(WorkRecordDailyMapper.class);
    private final ContractMapper contractMapper = mock(ContractMapper.class);

    private List<Contract> contracts = List.of();

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    /** 契約 n 件分の材料を用意し、mockの戻り値を仕込む。 */
    private ComplianceDocumentServiceImpl serviceWithContracts(int count) throws Exception {
        contracts = new ArrayList<>();
        List<ContractComplianceProfile> profiles = new ArrayList<>();
        List<EngineerDispatchEmployment> employments = new ArrayList<>();
        List<DocumentDelivery> deliveries = new ArrayList<>();
        for (long i = 1; i <= count; i++) {
            Contract contract = new Contract();
            contract.setId(i);
            contract.setContractNo("C-" + i);
            contract.setContractType("派遣");
            contract.setEngineerId(1000 + i);
            contract.setCustomerId(2000 + i);
            contract.setStartDate(LocalDate.of(2026, 4, 1));
            contract.setEndDate(LocalDate.of(2027, 3, 31));
            contracts.add(contract);

            ContractComplianceProfile profile = new ContractComplianceProfile();
            profile.setContractId(i);
            profile.setDispatchOfficeId(7L);
            profile.setDispatchPeriodStart(LocalDate.of(2026, 4, 1));
            profile.setDispatchPeriodEnd(LocalDate.of(2027, 3, 31));
            profiles.add(profile);

            EngineerDispatchEmployment employment = new EngineerDispatchEmployment();
            employment.setId(i);
            employment.setEngineerId(1000 + i);
            employment.setEmploymentTermType(i % 2 == 0
                    ? EngineerDispatchEmployment.TERM_INDEFINITE
                    : EngineerDispatchEmployment.TERM_FIXED_TERM);
            employment.setEmploymentEndDate(LocalDate.of(2027, 3, 31));
            employment.setValidFrom(LocalDate.of(2026, 4, 1));
            employments.add(employment);

            DocumentDelivery delivery = new DocumentDelivery();
            delivery.setId(5000 + i);
            delivery.setContractId(i);
            delivery.setDeliveredAt(LocalDateTime.of(2026, 5, 1, 10, 0));
            delivery.setLedgerContentHash("stored-hash-" + i);
            deliveries.add(delivery);
        }
        when(contractService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(contracts);
        when(profileMapper.selectList(any())).thenReturn(profiles);
        when(employmentMapper.selectList(any())).thenReturn(employments);
        when(deliveryMapper.selectList(any())).thenReturn(deliveries);
        when(engineerMapper.selectBatchIds(anyCollection())).thenAnswer(invocation -> {
            List<Engineer> result = new ArrayList<>();
            for (Object id : (java.util.Collection<?>) invocation.getArgument(0)) {
                Engineer engineer = new Engineer();
                engineer.setId((Long) id);
                engineer.setFullName("要員" + id);
                result.add(engineer);
            }
            return result;
        });
        when(customerMapper.selectBatchIds(anyCollection())).thenAnswer(invocation -> {
            List<Customer> result = new ArrayList<>();
            for (Object id : (java.util.Collection<?>) invocation.getArgument(0)) {
                Customer customer = new Customer();
                customer.setId((Long) id);
                customer.setCompanyName("派遣先" + id);
                result.add(customer);
            }
            return result;
        });
        when(dispatchOfficeMapper.selectBatchIds(anyCollection())).thenAnswer(invocation -> {
            DispatchOffice office = new DispatchOffice();
            office.setId(7L);
            office.setName("架空事業所");
            return List.of(office);
        });
        when(snapshotWriter.breakDetailsSnapshots(any())).thenReturn(Map.of());
        when(dataScopeService.isScoped()).thenReturn(false);
        when(tenantResolver.currentTenantId()).thenReturn("default");
        when(complaintMapper.selectList(any())).thenReturn(List.of());
        when(trainingMapper.selectList(any())).thenReturn(List.of());
        when(consultingMapper.selectList(any())).thenReturn(List.of());
        when(stabilityMapper.selectList(any())).thenReturn(List.of());
        when(workRecordMapper.selectList(any())).thenReturn(List.of());
        when(workRecordDailyMapper.selectList(any())).thenReturn(List.of());
        when(contractMapper.selectList(any())).thenReturn(contracts);

        DispatchLedgerAssembler assembler = new DispatchLedgerAssembler(
                complaintMapper, trainingMapper, consultingMapper, stabilityMapper,
                workRecordMapper, workRecordDailyMapper, contractMapper, profileMapper,
                tenantResolver);

        Map<Class<?>, Object> known = Map.of(
                ContractService.class, contractService,
                ContractComplianceProfileMapper.class, profileMapper,
                DocumentDeliveryMapper.class, deliveryMapper,
                EngineerMapper.class, engineerMapper,
                CustomerMapper.class, customerMapper,
                ComplianceSnapshotWriter.class, snapshotWriter,
                DataScopeService.class, dataScopeService,
                ComplianceTenantResolver.class, tenantResolver);
        Constructor<?> constructor = ComplianceDocumentServiceImpl.class
                .getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object[] args = new Object[constructor.getParameterCount()];
        for (int i = 0; i < args.length; i++) {
            Class<?> type = constructor.getParameterTypes()[i];
            args[i] = known.getOrDefault(type, mock(type));
        }
        ComplianceDocumentServiceImpl service =
                (ComplianceDocumentServiceImpl) constructor.newInstance(args);
        setField(service, "dispatchEmploymentMapper", employmentMapper);
        setField(service, "dispatchOfficeMapper", dispatchOfficeMapper);
        setField(service, "ledgerAssembler", assembler);
        return service;
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private int mapperCallCount() {
        int total = 0;
        for (Object mapper : List.of(contractService, profileMapper, deliveryMapper,
                engineerMapper, customerMapper, dispatchOfficeMapper, employmentMapper,
                complaintMapper, trainingMapper, consultingMapper, stabilityMapper,
                workRecordMapper, workRecordDailyMapper, contractMapper)) {
            total += mockingDetails(mapper).getInvocations().size();
        }
        return total;
    }

    private void clearCounts() {
        clearInvocations(contractService, profileMapper, deliveryMapper, engineerMapper,
                customerMapper, dispatchOfficeMapper, employmentMapper, complaintMapper,
                trainingMapper, consultingMapper, stabilityMapper, workRecordMapper,
                workRecordDailyMapper, contractMapper);
    }

    @Test
    void 契約件数が増えてもSQL本数は増えない() throws Exception {
        loginAs("管理者");
        ComplianceDocumentServiceImpl service = serviceWithContracts(5);
        clearCounts();
        var small = service.listLedgers(null, null, null, null, null, null, 1, 100);
        int smallCalls = mapperCallCount();
        assertThat(small.getTotal()).isEqualTo(5);
        assertThat(small.getRecords()).hasSize(5);
        assertThat(small.getRecords().get(0).getWorkerName()).isNotBlank();
        assertThat(small.getRecords().get(0).getLatestLedgerDeliveryId()).isNotNull();

        service = serviceWithContracts(80);
        clearCounts();
        var large = service.listLedgers(null, null, null, null, null, null, 1, 100);
        int largeCalls = mapperCallCount();
        assertThat(large.getTotal()).isEqualTo(80);
        assertThat(large.getRecords()).hasSize(80);
        // 契約ごとに読む実装では件数に比例して増える。batch化後は同数になる。
        assertThat(largeCalls).isEqualTo(smallCalls);
    }

    @Test
    void ページ送りと無期有期と期間で絞れる() throws Exception {
        loginAs("HR");
        ComplianceDocumentServiceImpl service = serviceWithContracts(30);

        var page2 = service.listLedgers(null, null, null, null, null, null, 2, 20);
        assertThat(page2.getTotal()).isEqualTo(30);
        assertThat(page2.getRecords()).hasSize(10);
        assertThat(page2.getCurrent()).isEqualTo(2);

        // 偶数IDが無期（15件）、奇数IDが有期（15件）
        var indefinite = service.listLedgers(null, "INDEFINITE", null, null, null, null, 1, 100);
        assertThat(indefinite.getTotal()).isEqualTo(15);
        assertThat(indefinite.getRecords())
                .allMatch(dto -> "INDEFINITE".equals(dto.getEmploymentTermType()));

        // 派遣期間（2026-04-01〜2027-03-31）と重ならない期間では0件
        var outside = service.listLedgers(null, null, null,
                LocalDate.of(2028, 1, 1), null, null, 1, 20);
        assertThat(outside.getTotal()).isZero();
        assertThat(outside.getRecords()).isEmpty();

        // sizeの上限は100（全件取得に化けない）
        var capped = service.listLedgers(null, null, null, null, null, null, 1, 10000);
        assertThat(capped.getSize()).isEqualTo(100);
    }

    @Test
    void 管理者とHR以外は403で何も読まない() throws Exception {
        ComplianceDocumentServiceImpl service = serviceWithContracts(3);
        loginAs("営業");
        clearCounts();
        assertThatThrownBy(() -> service.listLedgers(null, null, null, null, null, null, 1, 20))
                .isInstanceOf(BusinessException.class);
        assertThat(mapperCallCount()).isZero();
    }
}
