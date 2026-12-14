package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #454: ステージ変更モーダルが遷移可能な選択肢だけを選べるようにする契約。 */
class CandidateStageOptionsContractTest {

    @Test
    void modalRestrictsOptionsToAdjacentAndTerminalStages() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/candidate.js"));
        assertTrue(js.contains("allowedCandidateStages(candidateCurrentStage)"));
        assertTrue(js.contains("option.disabled = !allowed.includes(option.value)"));
        assertTrue(js.contains("select.value = candidateCurrentStage"));
        assertTrue(js.contains("candidateCurrentStage = c.currentStage"));
    }
}
