package com.ses.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.BaseIntegrationTest;
import com.ses.entity.Engineer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** #795: 要員検索で % と _ がワイルドカードにならないこと。 */
class EngineerLikeEscapeTest extends BaseIntegrationTest {

    @Autowired
    private EngineerMapper engineerMapper;

    private void insert(String name) {
        engineerMapper.insert(Engineer.builder()
                .tenantId("default").legalEntityId(1L)
                .fullName(name).employmentType("正社員").status("Bench").build());
    }

    private long searchTotal(String fullName) {
        return engineerMapper.selectPageForTenant(new Page<>(1, 20), "default", null,
                fullName, null, null, null, null, null, false).getTotal();
    }

    @Test
    @DisplayName("#795: % と _ は文字として一致し全件返らない")
    void percentAndUnderscoreAreLiteral() {
        String suffix = "-" + System.nanoTime();
        insert("通常要員" + suffix);
        insert("割引%要員" + suffix);
        insert("下線_要員" + suffix);

        assertThat(searchTotal("%要員" + suffix)).isEqualTo(1);
        assertThat(searchTotal("_要員" + suffix)).isEqualTo(1);
        assertThat(searchTotal(suffix)).isEqualTo(3);
    }
}
