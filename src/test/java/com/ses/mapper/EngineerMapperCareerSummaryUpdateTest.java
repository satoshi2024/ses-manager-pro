package com.ses.mapper;

import com.ses.BaseIntegrationTest;
import com.ses.entity.Engineer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #861: 更新経路（{@code updateByIdForTenant}）で職務要約・自己PRが黙って欠落しないこと。
 * 新規登録では保存されるのに更新だけ反映されなかったため、実SQLで更新・空クリア（NULL戻し）・
 * tenant不一致で書けないことを確かめる。
 */
class EngineerMapperCareerSummaryUpdateTest extends BaseIntegrationTest {

    @Autowired
    private EngineerMapper engineerMapper;

    @Test
    @DisplayName("#861: 職務要約・自己PRの更新と空クリアが永続化され、他tenantでは書けない")
    void careerSummaryAndSelfPrAreUpdatedAndCleared() {
        Engineer engineer = Engineer.builder()
                .tenantId("default").legalEntityId(1L)
                .fullName("職務要約更新テスト-" + System.nanoTime())
                .employmentType("正社員").status("Bench")
                .careerSummary("作成時の職務要約").selfPr("作成時の自己PR")
                .build();
        engineerMapper.insert(engineer);
        Engineer created = engineerMapper.selectByIdForTenant(engineer.getId(), "default");
        assertThat(created.getCareerSummary()).isEqualTo("作成時の職務要約");
        assertThat(created.getSelfPr()).isEqualTo("作成時の自己PR");

        // 更新（PUT相当）: 両項目とも新しい値へ置き換わる
        created.setCareerSummary("更新後の職務要約");
        created.setSelfPr("更新後の自己PR");
        assertThat(engineerMapper.updateByIdForTenant(created, "default", created.getVersion()))
                .isEqualTo(1);
        Engineer updated = engineerMapper.selectByIdForTenant(engineer.getId(), "default");
        assertThat(updated.getCareerSummary()).isEqualTo("更新後の職務要約");
        assertThat(updated.getSelfPr()).isEqualTo("更新後の自己PR");

        // 他tenantからは書けない（値は変わらない）
        updated.setCareerSummary("他tenantからの上書き");
        assertThat(engineerMapper.updateByIdForTenant(updated, "other-tenant", updated.getVersion()))
                .isZero();
        assertThat(engineerMapper.selectByIdForTenant(engineer.getId(), "default").getCareerSummary())
                .isEqualTo("更新後の職務要約");

        // 編集で空にしたらNULLへ戻る（ALWAYS項目の空クリア）
        Engineer current = engineerMapper.selectByIdForTenant(engineer.getId(), "default");
        current.setCareerSummary(null);
        current.setSelfPr(null);
        assertThat(engineerMapper.updateByIdForTenant(current, "default", current.getVersion()))
                .isEqualTo(1);
        Engineer cleared = engineerMapper.selectByIdForTenant(engineer.getId(), "default");
        assertThat(cleared.getCareerSummary()).isNull();
        assertThat(cleared.getSelfPr()).isNull();
    }
}
