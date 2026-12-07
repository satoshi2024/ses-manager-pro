package com.ses.service.servicedesk;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.config.feature.Feature;
import com.ses.dto.portal.PortalServiceRequestDto;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.entity.Customer;
import com.ses.entity.ServiceRequest;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.mapper.CustomerMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-B03（feature-enablement-console design §8.4、FE-AC-010-01）: DB の源の context では、portal の一覧は画面で変える設定
 * （{@code t_feature_enablement_setting}）の公開範囲を判定のたびに読む。設定の行が無ければ portal 起票だけ（本番の既定）、公開範囲を
 * 変えれば次の一覧から社内登録の問い合わせも出し、未設定へ戻せば次の一覧から出さない（再起動しない）。
 * {@link PortalServiceRequestVisibilityIntegrationTest}（property の源）の DB の源の変種。行は試験の transaction の中で入れ、rollback で
 * 消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional
class PortalServiceRequestVisibilityDatabaseSourceTest {

    private static final String KEY = FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE;

    @Autowired
    private ServiceRequestService serviceRequestService;
    @Autowired
    private CustomerMapper customerMapper;
    @Autowired
    private PortalServiceRequestVisibilityPolicy policy;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;

    private Customer customer;
    private ServiceRequest internalRequest;
    private ServiceRequest portalRequest;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        customer = new Customer();
        customer.setTenantId("default");
        customer.setCompanyName("公開範囲DB源テスト顧客-" + UUID.randomUUID().toString().substring(0, 8));
        customerMapper.insert(customer);
        internalRequest = serviceRequestService.createRequest(request("社内で代理起票", "PORTAL"), 100L, false, null);
        portalRequest = serviceRequestService.createRequest(request("portalから起票", null), 100L, true, 200L);
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    void 画面で変える公開範囲は次の一覧から効き未設定へ戻すとportal起票だけになる() {
        holder.reload();
        assertThat(policy.describe()).contains("判定のたびに読む");
        assertThat(portalIds()).as("設定の行が無ければ portal 起票だけ").containsExactly(portalRequest.getId());

        FeatureEnablementH2Fixture fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        fixture.settingDirectly(KEY, "2000-01-01T00:00:00+09:00", fixture.admin());
        holder.reload();
        assertThat(portalIds()).as("変えた公開範囲の後に作成された社内登録も出す")
                .containsExactlyInAnyOrder(portalRequest.getId(), internalRequest.getId());
        assertThat(serviceRequestService.getPortalDetail(internalRequest.getId(), customer.getId()).getId())
                .isEqualTo(internalRequest.getId());

        jdbc.update("UPDATE t_feature_enablement_setting SET setting_value = NULL, version = 1 "
                + "WHERE tenant_id = 'default' AND setting_key = ?", KEY);
        holder.reload();
        assertThat(portalIds()).as("未設定へ戻した次の一覧から社内登録を出さない").containsExactly(portalRequest.getId());
    }

    /** ENT-FE-C1b（P3-3）: DB を直接変えた扱えない年の値は、照会へ渡さず portal 起票だけにする（一覧を失敗させない）。 */
    @Test
    void 扱えない年の公開範囲はportal起票だけになり一覧は失敗しない() {
        FeatureEnablementH2Fixture fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        fixture.settingDirectly(KEY, "-999999999-01-01T00:00:00+18:00", fixture.admin());
        holder.reload();
        assertThat(policy.visibleSince()).isEmpty();
        assertThat(portalIds()).containsExactly(portalRequest.getId());
    }

    private java.util.List<Long> portalIds() {
        Page<PortalServiceRequestDto> page = serviceRequestService.searchPortalRequests(1, 50, null, null, customer.getId());
        return page.getRecords().stream().map(PortalServiceRequestDto::getId).toList();
    }

    private ServiceRequestCreateRequest request(String subject, String channel) {
        return ServiceRequestCreateRequest.builder()
                .customerId(customer.getId())
                .category("OTHER")
                .priority("P3")
                .channel(channel)
                .subject(subject)
                .description(subject + "の内容")
                .build();
    }
}
