package com.ses.service.ai;

import com.ses.config.ProductionUploadPathValidator;
import com.ses.dto.ai.AiEvaluationDashboardDto;
import com.ses.dto.skillsheet.SkillSheetDto;
import com.ses.dto.skillsheet.SkillSheetDtoMapper;
import com.ses.dto.skillsheet.SkillSheetOptions;
import com.ses.entity.AuditLog;
import com.ses.entity.Engineer;
import com.ses.mapper.AuditLogMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** AIへ送る前の伏せ字（#1273）、提案文の指示（#1281）、利用量と費用（#1280）、保存先の起動検査（#1278）。 */
class Issue1273And1280AiTest {

    @ParameterizedTest
    @ValueSource(strings = {"生年月日は1985年4月12日です", "生年月日: 1985/04/12", "生年月日 昭和60年4月12日",
            "1985年4月12日生まれの要員", "誕生日 １９８５－０４－１２", "S60.4.12生まれ"})
    void 生年月日を伏せる(String text) {
        String masked = AiPiiMasker.maskContacts(text);
        assertThat(masked).contains("[MASKED]").doesNotContain("4月12", "04/12", "04-12", "4.12");
    }

    @ParameterizedTest
    @ValueSource(strings = {"口座番号は1234567です", "みずほ銀行 渋谷支店 普通 1234567", "普通預金 1234567",
            "口座番号：１２３４５６７", "口座: みずほ銀行 渋谷支店 1234567", "口座 みずほ銀行 渋谷支店 12345",
            "口座は12345です", "普通 12345", "当座 001-12345", "記号 12345 番号 1234567"})
    void 口座番号を伏せる(String text) {
        assertThat(AiPiiMasker.maskContacts(text)).contains("[MASKED]").doesNotContain("1234567", "12345");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026年4月1日から参画できます", "単価は650000円です", "普通 600000円 くらいです",
            "契約期間 2026/04/01 から 2026/09/30", "Java 8年 と SQL 5年"})
    void 普通の日付と金額は残す(String text) {
        assertThat(AiPiiMasker.maskContacts(text)).isEqualTo(text);
    }

    @Test
    void 匿名のスキルシートだけ自由文の電話とメールを伏せる() {
        Engineer engineer = new Engineer();
        engineer.setFullName("架空 太郎");
        engineer.setSelfPr("連絡は 090-1111-2222 か taro@example.invalid へ。①設計が得意です");
        SkillSheetDto anonymous = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(), List.of(),
                new SkillSheetOptions(true, "STANDARD"));
        assertThat(anonymous.getSelfPr()).contains("（非公開）").doesNotContain("090", "example");
        SkillSheetDto named = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(), List.of(),
                new SkillSheetOptions(false, "STANDARD"));
        assertThat(named.getSelfPr()).isEqualTo(engineer.getSelfPr());
        assertThat(AiPiiMasker.maskEmailAndPhone("①設計 ㈱", "x")).isEqualTo("①設計 ㈱");
    }

    @Test
    void 提案文の指示は登録の無い経験を書かせない() throws Exception {
        assertThat(Files.readString(Path.of(
                "src/main/java/com/ses/service/ai/impl/ProposalDraftServiceImpl.java")))
                .contains("要員の情報に無い経験・実績は書かないでください。",
                        "要員が経験したこととして書かないでください。");
    }

    @Test
    void 取込の利用も用途ごとに数え単価から費用を出す() {
        AuditLogMapper mapper = mock(AuditLogMapper.class);
        SystemConfigService config = mock(SystemConfigService.class);
        when(mapper.selectOrdinaryAiExternalSendForLimits(eq(LocalDate.of(2026, 12, 1).atStartOfDay()),
                eq("&tenant=default&"), any(), any(), any())).thenReturn(List.of(
                row("INGEST_RESUME", "outcome=RESPONSE_RECEIVED;inTok=1000000;outTok=400000;thinkTok=100000;totTok=1500000"),
                row("INGEST_RESUME", "outcome=MAY_HAVE_BEEN_SENT;inTok=-;outTok=-;thinkTok=-;totTok=-"),
                row("CHAT", "outcome=NOT_STARTED;inTok=-;outTok=-;thinkTok=-;totTok=-")));
        AiOrdinaryUsageSummaryService service = new AiOrdinaryUsageSummaryService(mapper, config);
        when(config.getDecimal(any(), any())).thenReturn(BigDecimal.ZERO);
        assertThat(service.monthlyUsage("default", LocalDate.of(2026, 12, 24)))
                .singleElement().satisfies(usage -> assertThat(usage.getCostJpy()).isNull());

        when(config.getDecimal(eq(AiOrdinaryUsageSummaryService.PRICE_INPUT), any())).thenReturn(new BigDecimal("40"));
        when(config.getDecimal(eq(AiOrdinaryUsageSummaryService.PRICE_OUTPUT), any())).thenReturn(new BigDecimal("300"));
        AiEvaluationDashboardDto.UsageRow usage = service.monthlyUsage("default", LocalDate.of(2026, 12, 24)).get(0);
        assertThat(usage.getUseCase()).isEqualTo("INGEST_RESUME");
        assertThat(usage.getRequestCount()).isEqualTo(2);
        assertThat(usage.getUnmeasuredCount()).isEqualTo(1);
        assertThat(usage.getTokenOutput()).isEqualTo(500_000);
        assertThat(usage.getCostJpy()).isEqualByComparingTo("190");
    }

    private static AuditLog row(String purpose, String state) {
        AuditLog row = new AuditLog();
        row.setApplicationCode(AiExternalSendAuditor.APPLICATION_RESULT);
        row.setBeforeState("decision=ordinary-external-send;digest=-;purpose=" + purpose + ";model=m");
        row.setAfterState(state);
        return row;
    }

    @Test
    void 本番で保存先が未設定か既定のままなら起動を止める() {
        for (String value : new String[]{null, "", "  ", "./uploads", "uploads"}) {
            assertThatThrownBy(() -> validator("prod", value).afterPropertiesSet())
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("UPLOAD_BASE_PATH");
        }
        validator("prod", "/app/uploads/current").afterPropertiesSet();
        validator("dev", "./uploads").afterPropertiesSet();
    }

    private static ProductionUploadPathValidator validator(String profile, String value) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        if (value != null) {
            environment.setProperty("app.upload.base-path", value);
        }
        return new ProductionUploadPathValidator(environment);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2019-04-01 生命保険システムの保守", "2019/04/01 生成AIの検証", "2020年4月1日 生体認証の導入",
            "銀行の口座管理システム 2019/04から参画", "証券口座開設システム 500名規模", "口座振替バッチ 1200本",
            "普通 2020/04から参画", "普通 2020-04から参画", "口座 2020 年度", "普通 1200行のバッチ", "口座システム 5000 TPS"})
    void 業務経歴の日付と数量は伏せない(String text) {
        assertThat(AiPiiMasker.maskContacts(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1985年4月12日生", "1985/04/12生、男性", "(1985年4月12日生)", "1985年4月12日生の要員"})
    void 生だけが付く生年月日も伏せる(String text) {
        assertThat(AiPiiMasker.maskContacts(text))
                .doesNotContain("1985").doesNotContain("12");
    }
}
