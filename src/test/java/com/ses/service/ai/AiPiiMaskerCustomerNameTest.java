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
    void フリガナ未登録のnull要素で落ちない() {
        // 会社名＋フリガナの組でフリガナがnull（未登録）でもNPEにしない。
        Project project = new Project();
        project.setProjectName("架空月見ソリューションズ様向け基幹刷新");
        Map<String, Object> fields = AiAllowlistFields.project(project,
                "株式会社架空月見ソリューションズ", null);
        assertEquals("[顧客]向け基幹刷新", fields.get("project.projectName"));
        // 全てnull・空文字でも案件名をそのまま返す。
        assertEquals("架空月見ソリューションズ様向け基幹刷新",
                AiAllowlistFields.project(project, null, "").get("project.projectName"));
        assertEquals("[顧客]向け基幹刷新",
                AiPiiMasker.maskCustomerName("架空月見ソリューションズ様向け基幹刷新",
                        java.util.Arrays.asList(null, "", "架空月見ソリューションズ")));
    }

    @Test
    void 短い英字核は英単語の内部で一致しない() {
        // 「IT」「AI」が一般的な英単語・略語の内部で一致して案件名を壊さない。
        assertEquals("GitHub Actions移行案件",
                AiPiiMasker.maskCustomerName("GitHub Actions移行案件", List.of("株式会社IT")));
        assertEquals("AIX案件",
                AiPiiMasker.maskCustomerName("AIX案件", List.of("株式会社AI")));
        // 単語として現れる場合は伏せる（法人格・区切り・日本語が隣接する形を含む）。
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("IT案件", List.of("株式会社IT")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("株式会社IT案件", List.of("IT")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("IT株式会社案件", List.of("IT")));
        assertEquals("[顧客]・ML案件",
                AiPiiMasker.maskCustomerName("AI・ML案件", List.of("株式会社AI")));
        assertEquals("基幹刷新([顧客])",
                AiPiiMasker.maskCustomerName("基幹刷新(IT様)", List.of("株式会社IT")));
    }

    @Test
    void 区切り文字入り表記も伏せる() {
        for (String projectName : List.of(
                "架空月見・ソリューションズ案件",
                "架空月見-ソリューションズ案件",
                "架空月見/ソリューションズ案件",
                "架空月見 ソリューションズ案件")) {
            assertEquals("[顧客]案件",
                    AiPiiMasker.maskCustomerName(projectName, List.of("架空月見ソリューションズ")),
                    projectName);
        }
        // 登録名側に区切りがある場合も、区切り無し・別の区切りの表記を伏せる。
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("架空月見ソリューションズ案件",
                        List.of("架空月見・ソリューションズ")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi Solutions向け開発",
                        List.of("Tsukimi-Solutions Inc.")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi-Solutions向け開発",
                        List.of("Tsukimi Solutions Inc.")));
    }

    @Test
    void かな混在と小書き大書きの表記ゆれも伏せる() {
        // カタカナ／ひらがなが文字単位で混在する表記。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("つきみソリューションズ向け開発",
                        List.of("ツキミソリューションズ")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("ツキミそりゅーしょんず向け開発",
                        List.of("ツキミソリューションズ")));
        // 小書きを大書きで書いた表記（りゆ・しよ）。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("つきみそりゆーしよんず向け開発",
                        List.of("ツキミソリューションズ")));
        // 長音をハイフンで書いた表記。
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("サ-バ-案件", List.of("株式会社サーバー")));
    }

    @Test
    void 二文字の一般語核は漏れ防止を優先して伏せる() {
        // 設計取舍: 日本語には単語境界が無く、境界条件を付けると「東京向け開発」が
        // 漏れるため、一般語と重なる2文字核も過剰に伏せる側を維持する。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("東京向け開発", List.of("株式会社東京")));
        assertEquals("[顧客]都内勤務案件",
                AiPiiMasker.maskCustomerName("東京都内勤務案件", List.of("株式会社東京")));
        // 略称は登録名から導けないため残留する（対象外として明記）。
        assertEquals("月見向け開発",
                AiPiiMasker.maskCustomerName("月見向け開発",
                        List.of("株式会社架空月見ソリューションズ")));
    }

    @Test
    void 英字法人格と法人格後の敬称も残さない() {
        // カンマ区切りの法人格（Tsukimi, Inc.）を残さない。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi, Inc.向け開発", List.of("Tsukimi")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi, Inc.様向け開発", List.of("Tsukimi")));
        // 裸のKK・GK（前後どちらも）を残さない。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi KK向け開発", List.of("Tsukimi KK")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("KK Tsukimi向け開発", List.of("Tsukimi")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("Tsukimi GK案件", List.of("Tsukimi")));
        assertEquals("[顧客]案件",
                AiPiiMasker.maskCustomerName("GK Tsukimi案件", List.of("GK Tsukimi")));
        // 法人格の後に敬称が付く形も敬称だけ残さない。
        assertEquals("[顧客]向け基幹刷新",
                AiPiiMasker.maskCustomerName("架空月見株式会社様向け基幹刷新",
                        List.of("架空月見")));
    }

    @Test
    void 独立行政法人や英字の長い法人格でも裸の社名を漏らさない() {
        // 法人格が核に残ると、法人格無しの案件名表記が一致せず顧客名が漏れる。
        for (String registered : List.of(
                "独立行政法人月見", "地方独立行政法人月見", "国立大学法人月見",
                "特定目的会社月見", "(社)月見", "(財)月見", "㈳月見", "㈶月見")) {
            assertEquals("[顧客]向け開発",
                    AiPiiMasker.maskCustomerName("月見向け開発", List.of(registered)),
                    "登録名: " + registered);
        }
        for (String registered : List.of(
                "Tsukimi Limited", "Tsukimi Co.", "Tsukimi Company", "Tsukimi GmbH",
                "Tsukimi LLP", "Tsukimi PLC", "Tsukimi Pte. Ltd.", "Tsukimi Pty Ltd",
                "Tsukimi Sdn. Bhd.", "Tsukimi B.V.")) {
            assertEquals("[顧客]向け開発",
                    AiPiiMasker.maskCustomerName("Tsukimi向け開発", List.of(registered)),
                    "登録名: " + registered);
        }
        // 法人格付き表記そのものも法人格ごと伏せる。
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("独立行政法人月見向け開発", List.of("月見")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi Limited向け開発", List.of("Tsukimi")));
        assertEquals("[顧客]向け開発",
                AiPiiMasker.maskCustomerName("Tsukimi GmbH様向け開発", List.of("Tsukimi")));
    }

    @Test
    void 法人格だけの顧客名は核にしない() {
        // 登録名が法人格そのものだけの場合、法人格を核として過剰に伏せない。
        assertEquals("株式会社向け案件",
                AiPiiMasker.maskCustomerName("株式会社向け案件", List.of("株式会社")));
        assertEquals("有限会社向け案件",
                AiPiiMasker.maskCustomerName("有限会社向け案件", List.of("有限会社")));
        assertEquals("(株)向け案件",
                AiPiiMasker.maskCustomerName("(株)向け案件", List.of("(株)")));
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
