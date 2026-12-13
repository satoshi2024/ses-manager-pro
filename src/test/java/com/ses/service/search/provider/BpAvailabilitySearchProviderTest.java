package com.ses.service.search.provider;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.BpAvailability;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** #321: BP会社・外部要員の横断検索結果はスキルJSONでなく読みやすい表示になる。 */
@ExtendWith(MockitoExtension.class)
class BpAvailabilitySearchProviderTest {

    @Mock private BpAvailabilityMapper bpAvailabilityMapper;
    @Mock private DataScopeService dataScopeService;
    @InjectMocks private BpAvailabilitySearchProvider provider;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private BpAvailability bp(Long id, String skillsJson) {
        BpAvailability b = BpAvailability.builder()
                .tenantId("default")
                .bpCompany("架空緑丘テック株式会社")
                .initialName("R.K-05")
                .skillsJson(skillsJson)
                .status("提案可能")
                .build();
        b.setId(id);
        return b;
    }

    @Test
    void スキルJSONはカンマ区切り表示になり該当要員へリンクする() {
        Page<BpAvailability> page = new Page<>(1, 10);
        page.setRecords(List.of(
                bp(1L, "[\"Java\", \"Spring Boot\", \"AWS\"]"),
                bp(2L, null),
                bp(3L, "[\"Java\","),
                bp(4L, "Java, AWS"),
                bp(5L, "[\"<script>alert(1)</script>\"]"),
                bp(6L, "[]")));
        when(bpAvailabilityMapper.selectPage(any(Page.class), any())).thenReturn(page);

        List<GlobalSearchResultDTO> results = provider.search("株式", 10);

        assertThat(results).hasSize(6);
        assertThat(results.get(0).getSubtitle()).isEqualTo("Java、Spring Boot、AWS");
        assertThat(results.get(0).getUrl()).isEqualTo("/bp-availability/list?id=1");
        assertThat(results.get(1).getSubtitle()).isEqualTo("BP要員情報");
        // 壊れたJSONは生のまま出さない
        assertThat(results.get(2).getSubtitle()).isEqualTo("BP要員情報");
        assertThat(results.get(3).getSubtitle()).isEqualTo("Java, AWS");
        // 平文のまま返し、表示側でエスケープされる（下の契約で固定）
        assertThat(results.get(4).getSubtitle()).isEqualTo("<script>alert(1)</script>");
        assertThat(results.get(5).getSubtitle()).isEqualTo("BP要員情報");
        assertThat(results).allSatisfy(r ->
                assertThat(r.getSubtitle()).doesNotContain("[\""));
    }

    @Test
    void 表示側はsubtitleをエスケープし遷移先で該当要員を開く() throws Exception {
        String common = Files.readString(Path.of("src/main/resources/static/js/common.js"));
        assertThat(common).contains("SES.escapeHtml(item.subtitle)");
        String bpJs = Files.readString(Path.of("src/main/resources/static/js/modules/bp-availability.js"));
        assertThat(bpJs).contains("URLSearchParams", "editBpa(Number(targetId))");
    }
}
