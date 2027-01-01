package com.ses.controller.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ses.entity.TrainingHistory;
import com.ses.mapper.TrainingHistoryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 派遣の記録API（#1022）: 4区分の追加・訂正・取消・履歴、event_id冪等、
 * 契約なし訓練、複数要員一括、権限（マネージャーは区分と日付だけ・営業403・範囲外404）、
 * 苦情本文の監査・ログ非出力、記録のある契約の削除停止。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@WithMockUser(username = "9001", roles = "HR")
class DispatchRecordApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TrainingHistoryMapper trainingHistoryMapper;

    @Autowired
    private com.ses.mapper.DispatchRecordListMapper dispatchRecordListMapper;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    @Test
    void 四区分を追加でき一覧に出る() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records";

        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-c1\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の苦情内容\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("complaints"))
                .andExpect(jsonPath("$.data.stage").value("RECEIVED"))
                .andExpect(jsonPath("$.data.resolved").value(false))
                .andExpect(jsonPath("$.data.workerId").value(f.engineerId()));

        mockMvc.perform(post(base + "/trainings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(trainingBody("ev-t1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.method").value("OFF_JT"))
                .andExpect(jsonPath("$.data.minutes").value(480))
                .andExpect(jsonPath("$.data.paidFlag").value(true))
                .andExpect(jsonPath("$.data.freeFlag").value(true));

        mockMvc.perform(post(base + "/consultings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-cc1\",\"consultingDate\":\"2026-06-02\","
                                + "\"requestedOn\":\"2026-05-20\",\"consultantName\":\"架空担当者\","
                                + "\"method\":\"対面\",\"content\":\"架空の相談内容\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.consultantName").value("架空担当者"));

        mockMvc.perform(post(base + "/stability").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-s1\",\"recordKind\":\"HEARING\","
                                + "\"hearingOn\":\"2026-06-03\",\"hearingContent\":\"架空の希望内容\","
                                + "\"expectedPeriodBand\":\"B\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recordKind").value("HEARING"))
                // 希望聴取にも見込みの期間の区分が入る（#1101）
                .andExpect(jsonPath("$.data.expectedPeriodBand").value("B"));

        for (String kind : new String[]{"complaints", "trainings", "consultings", "stability"}) {
            mockMvc.perform(get(base + "/" + kind))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1));
        }
        // 全体一覧でも要員・派遣先・期間・区分で絞れる
        mockMvc.perform(get("/api/dispatch-management/records")
                        .param("kind", "trainings")
                        .param("workerId", String.valueOf(f.engineerId()))
                        .param("customerId", String.valueOf(f.customerId()))
                        .param("from", "2026-06-01").param("to", "2026-06-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].workerName").value("記録確認用要員"))
                .andExpect(jsonPath("$.data.records[0].customerName").value("記録確認用顧客"));
    }

    @Test
    void 苦情は受付と処理を分け未処理が先に出る() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/complaints";

        // 先に処理済みの案件を作る
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-case-a\",\"caseId\":\"case-a\",\"complaintType\":\"SOURCE\","
                                + "\"receivedAt\":\"2026-06-10\",\"content\":\"架空の苦情A\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-case-a2\",\"caseId\":\"case-a\",\"complaintType\":\"SOURCE\","
                                + "\"receivedAt\":\"2026-06-10\",\"action\":\"架空の処理\","
                                + "\"resolution\":\"架空の結果\",\"notifiedAt\":\"2026-06-12\","
                                + "\"processedOn\":\"2026-06-11\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("PROCESSING"))
                // 処理の行の日付は処理日（#1102）
                .andExpect(jsonPath("$.data.processedOn").value("2026-06-11"))
                .andExpect(jsonPath("$.data.recordDate").value("2026-06-11"));
        // 後から未処理の案件
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-case-b\",\"caseId\":\"case-b\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の苦情B\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get(base))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].caseId").value("case-b"))
                .andExpect(jsonPath("$.data[0].resolved").value(false));
    }

    @Test
    void 訂正と取消は新しい行を足し履歴に理由と操作者が残る() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/trainings";
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(trainingBody("ev-t-correct")))
                .andExpect(status().isOk());

        // 理由なしの訂正は400
        mockMvc.perform(post(base + "/ev-t-correct/correct").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(trainingBody("ev-t-correct-2")))
                .andExpect(status().isBadRequest());

        String corrected = trainingBody("ev-t-correct-2").replace("架空の訓練内容", "架空の訂正後内容");
        corrected = corrected.substring(0, corrected.length() - 1) + ",\"reason\":\"架空の訂正理由\"}";
        mockMvc.perform(post(base + "/ev-t-correct/correct").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(corrected))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eventType").value("CORRECTED"))
                .andExpect(jsonPath("$.data.content").value("架空の訂正後内容"))
                .andExpect(jsonPath("$.data.correctionReason").value("架空の訂正理由"))
                .andExpect(jsonPath("$.data.actorUserId").value(9001));

        // 一覧は新しい内容だけ、元の行はDBで変わっていない
        mockMvc.perform(get(base))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].content").value("架空の訂正後内容"));
        assertEquals("架空の訓練内容", jdbcTemplate.queryForObject(
                "SELECT content FROM t_training_history WHERE event_id='ev-t-correct'", String.class));

        // 訂正済みの行をもう一度訂正すると409（同時訂正の片方も同じ）
        String again = trainingBody("ev-t-correct-3");
        again = again.substring(0, again.length() - 1) + ",\"reason\":\"架空の理由\"}";
        mockMvc.perform(post(base + "/ev-t-correct/correct").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(again))
                .andExpect(status().isConflict());

        // 履歴で元の内容と理由・操作時刻が見られる
        mockMvc.perform(get(base + "/ev-t-correct-2/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].content").value("架空の訓練内容"))
                .andExpect(jsonPath("$.data[1].correctionReason").value("架空の訂正理由"))
                .andExpect(jsonPath("$.data[1].actorUserId").value(9001))
                .andExpect(jsonPath("$.data[1].occurredAt").exists());

        // 取消しで一覧から消え、履歴には残る
        mockMvc.perform(post(base + "/ev-t-correct-2/cancel").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-t-cancel\",\"reason\":\"架空の取消理由\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eventType").value("CANCELLED"));
        mockMvc.perform(get(base)).andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(base + "/ev-t-cancel/history"))
                .andExpect(jsonPath("$.data.length()").value(3));
    }

    @Test
    void 同じeventIdの再送は一件で内容が違えば409() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/consultings";
        String body = "{\"eventId\":\"ev-idem\",\"consultingDate\":\"2026-06-02\","
                + "\"content\":\"架空の相談内容\"}";
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eventId").value("ev-idem"));
        assertEquals(1, count("SELECT COUNT(*) FROM t_career_consulting_history WHERE event_id='ev-idem'"));

        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("架空の相談内容", "架空の別内容")))
                .andExpect(status().isConflict());
    }

    @Test
    void 契約の無い要員に入職時訓練と相談を登録できる() throws Exception {
        long engineerId = insertEngineer("入職時訓練用要員");
        mockMvc.perform(post("/api/dispatch-management/records/trainings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-hiring\",\"workerId\":" + engineerId + ","
                                + "\"startedAt\":\"2026-04-01T09:00:00\",\"endedAt\":\"2026-04-01T17:00:00\","
                                + "\"method\":\"OFF_JT\",\"paidFlag\":true,\"freeFlag\":true,"
                                + "\"category\":\"SAFETY_HEALTH\",\"atHiringFlag\":true,"
                                + "\"content\":\"架空の入職時訓練\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contractId").doesNotExist())
                .andExpect(jsonPath("$.data.atHiringFlag").value(true));

        mockMvc.perform(post("/api/dispatch-management/records/consultings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-no-contract-consult\",\"workerId\":" + engineerId + ","
                                + "\"consultingDate\":\"2026-04-02\",\"content\":\"架空の相談内容\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/dispatch-management/records")
                        .param("workerId", String.valueOf(engineerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(2));
    }

    @Test
    void 全体の一覧はDBで有効な行だけに絞り未処理の苦情を先にページ分けする() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records";
        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(post(base + "/trainings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(trainingBody("ev-page-t" + i)))
                    .andExpect(status().isOk());
        }
        // 取消した訓練は出ない
        mockMvc.perform(post(base + "/trainings/ev-page-t3/cancel").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-page-t3-x\",\"reason\":\"架空の理由\"}"))
                .andExpect(status().isOk());
        // 処理済みの案件（2行）と未処理の案件（1行、日付は一番古い）
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-page-a\",\"caseId\":\"page-a\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-10\",\"content\":\"架空の苦情A\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-page-a2\",\"caseId\":\"page-a\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-10\",\"resolution\":\"架空の結果\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-page-b\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-01-05\",\"content\":\"架空の苦情B\"}"))
                .andExpect(status().isOk());

        String contract = String.valueOf(f.contractId());
        mockMvc.perform(get("/api/dispatch-management/records").param("contractId", contract)
                        .param("current", "1").param("size", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.pages").value(2))
                .andExpect(jsonPath("$.data.records.length()").value(3))
                .andExpect(jsonPath("$.data.records[0].eventId").value("ev-page-b"))
                .andExpect(jsonPath("$.data.records[0].resolved").value(false))
                .andExpect(jsonPath("$.data.records[1].caseId").value("page-a"))
                .andExpect(jsonPath("$.data.records[1].resolved").value(true));
        mockMvc.perform(get("/api/dispatch-management/records").param("contractId", contract)
                        .param("current", "2").param("size", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(2))
                .andExpect(jsonPath("$.data.records[0].kind").value("trainings"));
        // 全件取得は許さず、件数は上限へ丸める
        mockMvc.perform(get("/api/dispatch-management/records").param("contractId", contract)
                        .param("size", "-1"))
                .andExpect(jsonPath("$.data.size").value(20));
        mockMvc.perform(get("/api/dispatch-management/records").param("contractId", contract)
                        .param("size", "999999"))
                .andExpect(jsonPath("$.data.size").value(1000));
    }

    @Test
    void データ範囲が限られる人には範囲内の契約と契約なし記録だけが出る() {
        Fixture inside = insertFixture("派遣", "稼動中");
        Fixture outside = insertFixture("派遣", "稼動中");
        for (Fixture f : java.util.List.of(inside, outside)) {
            jdbcTemplate.update("INSERT INTO t_career_consulting_history (tenant_id, contract_id, worker_id, "
                    + "event_id, consulting_date) VALUES ('default', ?, ?, ?, '2026-06-01')",
                    f.contractId(), f.engineerId(), "scope-c-" + f.contractId());
            jdbcTemplate.update("INSERT INTO t_career_consulting_history (tenant_id, contract_id, worker_id, "
                    + "event_id, consulting_date) VALUES ('default', NULL, ?, ?, '2026-05-01')",
                    f.engineerId(), "scope-w-" + f.engineerId());
        }
        var page = dispatchRecordListMapper.selectEffectivePage(
                com.ses.common.util.PageUtils.safePage(1, 100), "default", "consultings", null, null, null,
                null, null, java.util.Set.of(inside.contractId()), java.util.Set.of(inside.engineerId()));
        assertEquals(java.util.List.of("scope-c-" + inside.contractId(), "scope-w-" + inside.engineerId()),
                page.getRecords().stream().map(com.ses.dto.dispatch.DispatchRecordListKey::getEventId).toList());
        assertEquals(0, dispatchRecordListMapper.selectEffectivePage(
                com.ses.common.util.PageUtils.safePage(1, 100), "default", null, null, null, null,
                null, null, java.util.Set.of(), java.util.Set.of()).getTotal());
    }

    @Test
    void 五人の訓練一括登録と範囲外で全取消() throws Exception {
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) ids.append(',');
            ids.append(insertEngineer("一括訓練用要員" + i));
        }
        String bulk = "{\"eventId\":\"ev-bulk\",\"workerIds\":[" + ids + "],"
                + "\"startedAt\":\"2026-06-01T09:00:00\",\"endedAt\":\"2026-06-01T12:00:00\","
                + "\"method\":\"OJT\",\"paidFlag\":true,\"freeFlag\":true,"
                + "\"category\":\"CAREER_PLAN\",\"atHiringFlag\":false,\"content\":\"架空の一括訓練\"}";
        mockMvc.perform(post("/api/dispatch-management/records/trainings/bulk").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(bulk))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(5));
        assertEquals(5, count("SELECT COUNT(*) FROM t_training_history WHERE event_id LIKE 'ev-bulk:%'"));

        // 1人でも範囲外（存在しない要員）なら全部が取り消される
        String badBulk = bulk.replace("ev-bulk", "ev-bulk-bad")
                .replace(ids.toString(), ids + ",999999");
        mockMvc.perform(post("/api/dispatch-management/records/trainings/bulk").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(badBulk))
                .andExpect(status().isNotFound());
        assertEquals(0, count("SELECT COUNT(*) FROM t_training_history WHERE event_id LIKE 'ev-bulk-bad:%'"));
    }

    @Test
    void マネージャーは区分と日付だけで営業と要員は403で範囲外は404() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records";
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-secret\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の秘密の苦情本文\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base + "/consultings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-secret-cc\",\"consultingDate\":\"2026-06-02\","
                                + "\"consultantName\":\"架空担当者\",\"content\":\"架空の秘密の相談本文\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post(base + "/complaints").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-secret-2\",\"caseId\":\"ev-secret\","
                                + "\"complaintType\":\"CLIENT\",\"receivedAt\":\"2026-06-01\","
                                + "\"action\":\"架空の処理\",\"resolution\":\"架空の結果\","
                                + "\"processedOn\":\"2026-06-03\"}"))
                .andExpect(status().isOk());

        RequestPostProcessor manager = tenantAuthentication(9003L, "マネージャー");
        mockMvc.perform(get(base + "/complaints").with(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].kind").value("complaints"))
                .andExpect(jsonPath("$.data[0].receivedAt").value("2026-06-01"))
                // 処理済みかどうかと処理日はマネージャーにも返る（#1103・#1102）
                .andExpect(jsonPath("$.data[0].resolved").value(true))
                .andExpect(jsonPath("$.data[0].processedOn").value("2026-06-03"))
                .andExpect(jsonPath("$.data[0].content").doesNotExist())
                .andExpect(jsonPath("$.data[0].workerName").doesNotExist())
                .andExpect(content().string(not(containsString("架空の秘密の苦情本文"))));
        mockMvc.perform(get(base + "/consultings").with(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].consultantName").doesNotExist())
                .andExpect(content().string(not(containsString("架空の秘密の相談本文"))));
        mockMvc.perform(post(base + "/complaints").with(manager).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-mgr\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の内容\"}"))
                .andExpect(status().isForbidden());
        // 範囲外（存在しない）契約は404
        mockMvc.perform(get("/api/contracts/999999/dispatch-records/complaints").with(manager))
                .andExpect(status().isNotFound());

        RequestPostProcessor sales = tenantAuthentication(9002L, "営業");
        mockMvc.perform(get(base + "/complaints").with(sales)).andExpect(status().isForbidden());
        mockMvc.perform(post(base + "/complaints").with(sales).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-sales\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の内容\"}"))
                .andExpect(status().isForbidden());

        RequestPostProcessor member = tenantAuthentication(9004L, "要員");
        mockMvc.perform(get(base + "/complaints").with(member)).andExpect(status().isForbidden());
    }

    @Test
    void 派遣以外の契約は400で未来日と逆転した期間は拒否される() throws Exception {
        Fixture quasi = insertFixture("準委任", "稼動中");
        mockMvc.perform(get("/api/contracts/" + quasi.contractId() + "/dispatch-records/complaints"))
                .andExpect(status().isBadRequest());

        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records";
        mockMvc.perform(post(base + "/trainings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(trainingBody("ev-future").replace("2026-06-01", "2999-06-01")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(base + "/trainings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(trainingBody("ev-reversed")
                                .replace("2026-06-01T09:00:00", "2026-06-01T17:00:00")
                                .replace("2026-06-01T17:00:00\",\"method\"", "2026-06-01T09:00:00\",\"method\"")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-future-c\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2999-06-01\",\"content\":\"架空の内容\"}"))
                .andExpect(status().isBadRequest());
        // 処理日が申出を受けた日より前は拒否される（#1102）
        mockMvc.perform(post(base + "/complaints").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-processed-before\",\"complaintType\":\"CLIENT\","
                                + "\"receivedAt\":\"2026-06-10\",\"action\":\"架空の処理\","
                                + "\"processedOn\":\"2026-06-09\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 苦情の本文が監査ログとアプリログとエラー文に出ない() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String marker = "架空マーカー本文XYZ";
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            mockMvc.perform(post("/api/contracts/" + f.contractId() + "/dispatch-records/complaints")
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"eventId\":\"ev-marker\",\"complaintType\":\"CLIENT\","
                                    + "\"receivedAt\":\"2026-06-01\",\"content\":\"" + marker + "\"}"))
                    .andExpect(status().isOk());
            // エラーになる入力でも本文をエラー文へ入れない
            mockMvc.perform(post("/api/contracts/" + f.contractId() + "/dispatch-records/complaints")
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"eventId\":\"ev-marker-err\",\"complaintType\":\"CLIENT\","
                                    + "\"receivedAt\":\"2999-06-01\",\"content\":\"" + marker + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().string(not(containsString(marker))));
        } finally {
            root.detachAppender(appender);
            appender.stop();
        }
        for (ILoggingEvent event : appender.list) {
            assertTrue(!event.getFormattedMessage().contains(marker),
                    "アプリログに苦情本文が出ています");
        }
        assertEquals(0, count("SELECT COUNT(*) FROM t_audit_log WHERE uri LIKE '%" + marker + "%' "
                + "OR username LIKE '%" + marker + "%' OR application_code LIKE '%" + marker + "%'"));
    }

    @Test
    void 記録のある契約は削除できず取消済みだけでも消えない() throws Exception {
        Fixture f = insertFixture("派遣", "準備中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/complaints";
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-del\",\"complaintType\":\"SOURCE\","
                                + "\"receivedAt\":\"2026-06-01\",\"content\":\"架空の苦情内容\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(base + "/ev-del/cancel").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"ev-del-cancel\",\"reason\":\"架空の取消理由\"}"))
                .andExpect(status().isOk());

        // 記録は HR が付け、契約の削除は契約を変えられる人が行う（#1776）。
        mockMvc.perform(delete("/api/contracts/" + f.contractId()).with(csrf())
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(administrator())))
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("解約")));
        assertEquals(1, count("SELECT COUNT(*) FROM t_contract WHERE id=" + f.contractId()
                + " AND deleted_flag=0"));
        assertEquals(2, count("SELECT COUNT(*) FROM t_compliance_complaint_history "
                + "WHERE contract_id=" + f.contractId()));

        mockMvc.perform(delete("/api/contracts/" + f.contractId()).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void 雇用安定措置の四号三区分と期間区分ABCを登録できる() throws Exception {
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/stability";
        String[][] measures = {
                {"DIRECT_HIRE_REQUEST", "A"},
                {"NEW_DISPATCH_DESTINATION", "B"},
                {"INDEFINITE_EMPLOYMENT_SOURCE", "C"},
                {"CONTINUED_EMPLOYMENT_TRAINING", "A"},
                {"PLANNED_INTRODUCTION_DISPATCH", "B"},
                {"OTHER_MEASURE", "C"}};
        for (int i = 0; i < measures.length; i++) {
            mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"eventId\":\"ev-measure-" + i + "\",\"recordKind\":\"MEASURE\","
                                    + "\"measureType\":\"" + measures[i][0] + "\","
                                    + "\"implementedOn\":\"2026-06-05\",\"clientAccepted\":true,"
                                    + "\"expectedPeriodBand\":\"" + measures[i][1] + "\","
                                    + "\"action\":\"架空の措置内容\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.measureType").value(measures[i][0]))
                    .andExpect(jsonPath("$.data.expectedPeriodBand").value(measures[i][1]));
        }
        mockMvc.perform(get(base))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(6));
    }

    @Test
    void 二号措置の結果は選択値だけ受け付ける() throws Exception {
        // #1112・#1113: 結果は就業した／しなかったの選択値。自由文は400。
        Fixture f = insertFixture("派遣", "稼動中");
        String base = "/api/contracts/" + f.contractId() + "/dispatch-records/stability";
        String body = "{\"eventId\":\"%s\",\"recordKind\":\"MEASURE\","
                + "\"measureType\":\"NEW_DISPATCH_DESTINATION\","
                + "\"implementedOn\":\"2026-06-05\",\"expectedPeriodBand\":\"B\","
                + "\"action\":\"架空の措置内容\",\"outcome\":\"%s\"}";
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(String.format(body, "ev-outcome-1", "就業した")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("就業した"));
        // 旧・完全一致値は確定値へ寄せて保存する
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(String.format(body, "ev-outcome-2", "就業に至らなかった")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("就業しなかった"));
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(String.format(body, "ev-outcome-3", "就業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("就業した"));
        // 自由文は受け付けない（部分一致で誤集計しないため）
        mockMvc.perform(post(base).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(String.format(body, "ev-outcome-4", "就業する予定")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 追記専用mapperは更新と削除を拒否する() {
        TrainingHistory entity = new TrainingHistory();
        entity.setId(1L);
        assertThrows(UnsupportedOperationException.class, () -> trainingHistoryMapper.updateById(entity));
        assertThrows(UnsupportedOperationException.class, () -> trainingHistoryMapper.deleteById(1L));
    }

    // ---------------------------------------------------------------

    private String trainingBody(String eventId) {
        return "{\"eventId\":\"" + eventId + "\","
                + "\"startedAt\":\"2026-06-01T09:00:00\",\"endedAt\":\"2026-06-01T17:00:00\","
                + "\"method\":\"OFF_JT\",\"paidFlag\":true,\"freeFlag\":true,"
                + "\"category\":\"CAREER_PLAN\",\"atHiringFlag\":false,\"content\":\"架空の訓練内容\"}";
    }

    private record Fixture(long contractId, long engineerId, long customerId) {
    }

    private Fixture insertFixture(String contractType, String status) {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', NULL, '記録確認用顧客')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM m_customer WHERE company_name='記録確認用顧客'", Long.class);
        long engineerId = insertEngineer("記録確認用要員");
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (NULL, '記録確認用案件', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_project WHERE project_name='記録確認用案件'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                        + "start_date, end_date, status, selling_price, cost_price, contract_no) "
                        + "VALUES ('default', NULL, ?, ?, ?, ?, '2026-01-01', '2026-12-31', ?, 100, 50, ?)",
                engineerId, projectId, customerId, contractType, status,
                "C-REC-" + System.nanoTime());
        Long contractId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
        return new Fixture(contractId, engineerId, customerId);
    }

    private long insertEngineer(String name) {
        jdbcTemplate.update("INSERT INTO t_engineer "
                        + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                        + "VALUES ('default', NULL, ?, '男性', '1990-04-01', '正社員', 'Bench')", name);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_engineer WHERE full_name=?", Long.class, name);
    }

    private RequestPostProcessor tenantAuthentication(long userId, String role) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(com.ses.test.TenantTestSecurity.authentication(
                        userId, String.valueOf(userId), "default", role));
    }

    private int count(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static org.springframework.security.core.Authentication administrator() {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(9001L);
        user.setUsername("9001");
        user.setPassword("x");
        user.setRole("管理者");
        user.setStatus(1);
        var authorities = java.util.List.of(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者"));
        return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new com.ses.config.LoginUser(user, authorities, "default"), null, authorities);
    }
}
