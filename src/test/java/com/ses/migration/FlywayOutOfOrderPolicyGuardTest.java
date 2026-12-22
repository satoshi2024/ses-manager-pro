package com.ses.migration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flyway out-of-order 方針の固定（#858 項目1）。
 *
 * <p>V231 が V232／V233 より後にマージされたため、V232／V233 まで適用済みの DB は
 * out-of-order=false のままでは起動できない。恒常的に true にすると今後の migration の
 * 適用順序保証が失われるため、設定は false のままにし、該当環境だけ一回限りの
 * 上書きで後追い適用する（deploy-runbook §3.5.1）。この方針を guard で固定する。
 * 対象環境の有無の確認自体は運用側の作業であり、ここでは扱わない。</p>
 */
class FlywayOutOfOrderPolicyGuardTest {

    @Test
    void outOfOrderは恒常設定では無効のままである() throws Exception {
        String applicationYml = Files.readString(
                Path.of("src/main/resources/application.yml"));
        assertThat(applicationYml)
                .as("dev/test の起動時 migrate は順序保証のため out-of-order=false")
                .contains("out-of-order: false")
                .doesNotContain("out-of-order: true");

        String prodConf = Files.readString(Path.of("ops/flyway/flyway-prod.conf"));
        assertThat(prodConf)
                .as("prod 専用 job も outOfOrder=false（救済は一回限りの環境変数上書き）")
                .contains("flyway.outOfOrder=false")
                .doesNotContain("flyway.outOfOrder=true");
    }

    @Test
    void runbookにV231後追いの対象確認と一回限り適用手順がある() throws Exception {
        String runbook = Files.readString(
                Path.of(".kiro/specs/production-launch/deploy-runbook.md"));
        assertThat(runbook)
                .contains("3.5.1 V231 が V232／V233 より後にマージされた環境の救済")
                .contains("FLYWAY_OUT_OF_ORDER=true")
                .contains("SPRING_FLYWAY_OUT_OF_ORDER=true")
                .contains("対象環境の確認（運用側の作業。コードでは判定できない）");
    }
}
