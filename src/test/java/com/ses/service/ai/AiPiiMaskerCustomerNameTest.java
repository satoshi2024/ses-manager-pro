package com.ses.service.ai;

import com.ses.entity.Project;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * #879 案件名に含まれる顧客（取引先）名の伏せ字。
 * 法人格の前後・空白・敬称・かな表記・英字の大文字小文字の表記ゆれを吸収し、
 * 顧客名を含まない案件名は変えないことを固定する。
 */
class AiPiiMaskerCustomerNameTest {

    @Test
    void 案件名中の顧客名と敬称を伏せる() {
        assertEquals("会計システムPMO支援([顧客])",
                AiPiiMasker.maskCustomerName("会計システムPMO支援(架空月見ソリューションズ様)",
                        List.of("架空月見ソリューションズ")));
        assertEquals("[顧客]向け基幹刷新",
                AiPiiMasker.maskCustomerName("架空月見ソリューションズ様向け基幹刷新",
                        List.of("株式会社架空月見ソリューションズ")));
        assertEquals("[顧客]提案案件",
                AiPiiMasker.maskCustomerName("架空月見ソリューションズ御中提案案件",
                        List.of("架空月見ソリューションズ株式会社")));
    }

    @Test
    void 法人格の前後と空白の表記ゆれを吸収する() {
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("株式会社架空月見ソリューションズ案件",
                        List.of("架空月見ソリューションズ")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("架空月見ソリューションズ株式会社案件",
                        List.of("株式会社架空月見ソリューションズ")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("(株)架空月見 ソリューションズ案件",
                        List.of("架空月見ソリューションズ")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("架空月見　ソリューションズ案件",
                        List.of("株式会社 架空月見ソリューションズ")));
        // 全角括弧の法人格はNFKCで(株)になってから伏せる。
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("㈱架空月見ソリューションズ案件",
                        List.of("架空月見ソリューションズ")));
    }

    @Test
    void フリガナと英字表記も伏せる() {
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("ツキミソリューションズ向け開発",
                        List.of("架空月見ソリューションズ", "ツキミソリューションズ")));
        // カタカナ登録でもひらがな表記の案件名を伏せる。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("つきみそりゅーしょんず向け開発",
                        List.of("ツキミソリューションズ")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("TSUKIMI SOLUTIONS向け開発",
                        List.of("Tsukimi Solutions Inc.")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("TsukimiSolutions向け開発",
                        List.of("Tsukimi Solutions, Ltd.")));
    }

    @Test
    void 顧客名を含まない案件名は変えない() {
        assertEquals("会計システムPMO支援",
                AiPiiMasker.maskCustomerName("会計システムPMO支援",
                        List.of("架空月見ソリューションズ")));
        assertEquals("Java Web API開発",
                AiPiiMasker.maskCustomerName("Java Web API開発", List.of()));
        assertEquals("Java Web API開発",
                AiPiiMasker.maskCustomerName("Java Web API開発", null));
        // 核が1文字の顧客名は一般語と区別できないため伏せない。
        assertEquals("星空案件",
                AiPiiMasker.maskCustomerName("星空案件", List.of("株式会社星")));
    }

    @Test
    void allowlistの案件名に顧客名が残らない() {
        Project project = new Project();
        project.setProjectName("会計システムPMO支援(架空月見ソリューションズ様)");
        Map<String, Object> fields = AiAllowlistFields.project(project, "株式会社架空月見ソリューションズ");
        assertEquals("会計システムPMO支援([顧客])", fields.get("project.projectName"));
        assertFalse(String.valueOf(fields).contains("月見"));
    }
}
