package com.ses.service.labor;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1320: 期間の重なる2つの下書きを同時に確定すると両方確定してしまう問題の guard。
 *
 * <p>MySQL REPEATABLE-READ では、対象者行を lock する前の通常 SELECT で
 * 読み取り時点が決まるため、lock 後の重なり判定を通常 SELECT で行うと
 * 先行確定が見えない。H2 の fast suite ではこの分離レベル挙動を再現できない
 * ため、確定経路が {@code FOR UPDATE} の現在読み取りを使うことを固定する。
 * 実際の同時確定は実 MySQL での確認が別途必要。</p>
 */
class LaborConditionLockingReadGuardTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/java").resolve(relative),
                StandardCharsets.UTF_8);
    }

    @Test
    void 確定の重なり判定は現在読み取りで行う() throws Exception {
        String mapper = read("com/ses/mapper/LaborConditionMapper.java");
        assertThat(mapper).contains("selectForPersonForUpdate", "FOR UPDATE",
                "selectByIdForUpdate");

        String service = read("com/ses/service/labor/LaborConditionServiceImpl.java");
        // 確定対象の読み直しと、重なり判定・復帰版判定の対象者一覧は現在読み取り。
        assertThat(service).contains("entity = requireConditionForUpdate(id);");
        assertThat(service).contains(
                "for (LaborCondition other : selectForPersonForUpdate(e.getEngineerId(),");
        assertThat(service).contains(
                "for (LaborCondition other : selectForPersonForUpdate(confirmed.getEngineerId(),");
        // 対象者 lock の後に通常 SELECT で対象者一覧を引く経路を残さない
        // （一覧表示用の selectForPerson 自体は通常 SELECT のまま）。
        assertThat(service).doesNotContain(
                "selectForPerson(e.getEngineerId(), e.getCandidateId())",
                "selectForPerson(confirmed.getEngineerId(),");
    }
}
