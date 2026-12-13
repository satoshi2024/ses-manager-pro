package com.ses.service.servicedesk;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalCsatCreateRequest;
import com.ses.dto.portal.PortalServiceRequestDto;
import com.ses.dto.servicedesk.ServiceCommentCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestDto;
import com.ses.dto.servicedesk.ServiceRequestStatusChangeRequest;
import com.ses.dto.servicedesk.ServiceRequestUpdateRequest;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.entity.Project;
import com.ses.entity.Engineer;
import com.ses.entity.CustomerCsat;
import com.ses.entity.ServiceRequest;
import com.ses.entity.ServiceRequestSequence;
import com.ses.entity.ServiceSlaClock;
import com.ses.entity.ServiceSlaPolicy;
import com.ses.entity.SysUser;
import com.ses.mapper.CustomerCsatMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ServiceCommentMapper;
import com.ses.mapper.ServiceRequestMapper;
import com.ses.mapper.ServiceRequestSequenceMapper;
import com.ses.mapper.ServiceSlaClockMapper;
import com.ses.mapper.ServiceSlaPolicyMapper;
import com.ses.mapper.ServiceStateEventMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ServiceRequestServiceImplTest {

    @Autowired
    private ServiceRequestService serviceRequestService;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private ServiceRequestMapper serviceRequestMapper;

    @Autowired
    private ServiceSlaClockMapper slaClockMapper;

    @Autowired
    private ServiceCommentMapper commentMapper;

    @Autowired
    private ServiceStateEventMapper stateEventMapper;

    @Autowired
    private CustomerCsatMapper csatMapper;

    @Autowired
    private ServiceRequestSequenceMapper sequenceMapper;

    @Autowired
    private ServiceSlaPolicyMapper slaPolicyMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private CustomerContactMapper contactMapper;

    @Autowired
    private ProjectMapper projectMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private Customer testCustomer;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        testCustomer = new Customer();
        testCustomer.setTenantId("default");
        testCustomer.setCompanyName("株式会社テスト顧客CS");
        customerMapper.insert(testCustomer);
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @DisplayName("リクエストの新規起票とSLA時計の初期化・採番ができること")
    void testCreateRequest() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("CONTRACT")
                .priority("P1")
                .subject("契約期間の変更について")
                .description("来期からの契約期間の変更希望")
                .build();

        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);

        assertNotNull(created.getId());
        assertTrue(created.getRequestNo().startsWith("REQ-"));
        assertEquals("RECEIVED", created.getStatus());
        assertEquals(0, created.getReopenCount());

        ServiceSlaClock clock = slaClockMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaClock>()
                        .eq(ServiceSlaClock::getServiceRequestId, created.getId())
                        .eq(ServiceSlaClock::getRoundNo, 1)
        );
        assertNotNull(clock);
        assertNotNull(clock.getResponseDeadline());
        assertNotNull(clock.getResolveDeadline());
        assertEquals("RUNNING", clock.getStatus());
    }

    @Test
    @DisplayName("ステータス遷移（RECEIVED -> IN_PROGRESS -> WAITING_CUSTOMER -> IN_PROGRESS -> RESOLVED -> CLOSED -> REOPENED）とSLA時計制御")
    void testStatusTransitionAndSlaClocks() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P0")
                .subject("本番DB高負荷")
                .description("CPU使用率が100%に達しています")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);
        Long reqId = created.getId();

        // 1. RECEIVED -> IN_PROGRESS (初回応答)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").reason("担当エンジニア調査開始").version(0).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d1 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("IN_PROGRESS", d1.getStatus());
        assertNotNull(d1.getFirstResponseAt(), "初回応答日時が記録されていること");
        assertNotNull(d1.getCurrentSlaClock().getFirstRespondedAt());

        // 2. IN_PROGRESS -> WAITING_CUSTOMER (一時停止)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("WAITING_CUSTOMER").reason("再現ログの提供待ち").version(1).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d2 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("WAITING_CUSTOMER", d2.getStatus());
        assertEquals("PAUSED", d2.getCurrentSlaClock().getStatus());
        assertNotNull(d2.getCurrentSlaClock().getLastPausedAt());

        // 3. WAITING_CUSTOMER -> IN_PROGRESS (再開・SLA期限延長)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").reason("顧客からログ受領").version(2).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d3 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("IN_PROGRESS", d3.getStatus());
        assertEquals("RUNNING", d3.getCurrentSlaClock().getStatus());

        // 4. IN_PROGRESS -> RESOLVED (解決・SLA解決時計停止)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").reason("インデックス追加により負荷解消").version(3).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d4 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("RESOLVED", d4.getStatus());
        assertEquals("COMPLETED", d4.getCurrentSlaClock().getStatus());
        assertNotNull(d4.getResolvedAt());
        assertNotNull(d4.getCurrentSlaClock().getResolvedAt());

        // 5. RESOLVED -> CLOSED (終了)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("CLOSED").reason("顧客確認完了").version(4).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d5 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("CLOSED", d5.getStatus());
        assertNotNull(d5.getClosedAt());

        // 6. CLOSED -> REOPENED (再オープン・新SLAラウンド作成)
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("REOPENED").reason("同一事象の再発").version(5).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto d6 = serviceRequestService.getInternalDetail(reqId);
        assertEquals("IN_PROGRESS", d6.getStatus(), "再オープン後は自動的に IN_PROGRESS になること");
        assertEquals(1, d6.getReopenCount());
        assertEquals(2, d6.getCurrentSlaClock().getRoundNo(), "新しいラウンド2のSLA時計が作成されること");
        assertEquals("RUNNING", d6.getCurrentSlaClock().getStatus());

        // 過去のラウンド1のSLA時計がそのまま保持されていること
        ServiceSlaClock clockRound1 = slaClockMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaClock>()
                        .eq(ServiceSlaClock::getServiceRequestId, reqId)
                        .eq(ServiceSlaClock::getRoundNo, 1)
        );
        assertNotNull(clockRound1);
        assertEquals("COMPLETED", clockRound1.getStatus());
        assertNotNull(clockRound1.getResolvedAt());
    }

    @Test
    @DisplayName("許可されていない状態遷移とstale versionは409で拒否され、状態イベントを追加しないこと")
    void testStatusTransitionMatrixAndCas() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .subject("状態競合テスト")
                .description("状態機械とCASの検証")
                .build(), 100L, false, null);

        long initialEvents = stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId()));

        BusinessException invalid = assertThrows(BusinessException.class, () ->
                serviceRequestService.changeStatus(created.getId(),
                        ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").version(0).build(),
                        100L, "INTERNAL_USER", "管理者"));
        assertEquals(409, invalid.getCode());
        assertEquals(initialEvents, stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId())));

        serviceRequestService.changeStatus(created.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(0).build(),
                100L, "INTERNAL_USER", "管理者");
        long afterWinnerEvents = stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId()));

        BusinessException stale = assertThrows(BusinessException.class, () ->
                serviceRequestService.changeStatus(created.getId(),
                        ServiceRequestStatusChangeRequest.builder().toStatus("WAITING_CUSTOMER").version(0).build(),
                        100L, "INTERNAL_USER", "管理者"));
        assertEquals(409, stale.getCode());
        assertEquals(afterWinnerEvents, stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId())));
    }

    @Test
    @DisplayName("status変更のexpectedVersion省略はDB読込で補完せず400となり、副作用を残さないこと")
    void missingExpectedVersionIsRejectedBeforeStateChange() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .subject("version必須テスト")
                .description("省略されたversionを補完しない")
                .build(), 100L, false, null);
        long initialEvents = stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId()));

        BusinessException missing = assertThrows(BusinessException.class, () ->
                serviceRequestService.changeStatus(created.getId(),
                        ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").build(),
                        100L, "INTERNAL_USER", "管理者"));

        assertEquals(400, missing.getCode());
        assertEquals("RECEIVED", serviceRequestService.getInternalDetail(created.getId()).getStatus());
        assertEquals(initialEvents, stateEventMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ServiceStateEvent>()
                .eq(com.ses.entity.ServiceStateEvent::getServiceRequestId, created.getId())));
    }

    @Test
    @DisplayName("WAITING_CUSTOMERから直接解決しても停止区間を営業分で精算すること")
    void testWaitingCustomerDirectResolveClosesPauseInterval() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .subject("停止区間精算テスト")
                .description("解決遷移時のSLA停止精算")
                .build(), 100L, false, null);

        serviceRequestService.changeStatus(created.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(0).build(),
                100L, "INTERNAL_USER", "管理者");
        serviceRequestService.changeStatus(created.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("WAITING_CUSTOMER").version(1).build(),
                100L, "INTERNAL_USER", "管理者");
        ServiceSlaClock paused = slaClockMapper.selectOne(new LambdaQueryWrapper<ServiceSlaClock>()
                .eq(ServiceSlaClock::getServiceRequestId, created.getId())
                .eq(ServiceSlaClock::getRoundNo, 1));
        assertEquals("PAUSED", paused.getStatus());
        assertNotNull(paused.getLastPausedAt());

        serviceRequestService.changeStatus(created.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").version(2).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceSlaClock completed = slaClockMapper.selectById(paused.getId());
        assertEquals("COMPLETED", completed.getStatus());
        assertNull(completed.getLastPausedAt());
        assertNotNull(completed.getTotalPauseMinutes());
    }

    @Test
    @DisplayName("再オープン後の顧客公開返信で新ラウンドの初回応答が記録されること (#335)")
    void reopenedRoundRecordsFirstResponseOnPortalVisibleReply() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P0")
                .subject("再オープン初回応答テスト")
                .description("再オープン後の初回応答記録")
                .build(), 100L, false, null);
        Long reqId = created.getId();
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(0).build(),
                100L, "INTERNAL_USER", "管理者");
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").version(1).build(),
                100L, "INTERNAL_USER", "管理者");
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("REOPENED").reason("再発").version(2).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto reopened = serviceRequestService.getInternalDetail(reqId);
        assertEquals(2, reopened.getCurrentSlaClock().getRoundNo());
        assertNull(reopened.getCurrentSlaClock().getFirstRespondedAt(), "再オープン直後は未応答");
        assertNotNull(reopened.getFirstResponseAt(), "本体には1回目ラウンドの初回応答が残る");

        // 社内限定メモでは初回応答にしない。
        serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("社内メモ").visibility("INTERNAL").build(),
                100L, "INTERNAL_USER", "管理者", false);
        assertNull(serviceRequestService.getInternalDetail(reqId).getCurrentSlaClock().getFirstRespondedAt());

        // 顧客公開返信で2回目ラウンドの初回応答が記録される。
        serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("再オープン後の顧客向け返信")
                        .visibility("PORTAL_VISIBLE").build(),
                100L, "INTERNAL_USER", "管理者", false);
        ServiceRequestDto after = serviceRequestService.getInternalDetail(reqId);
        assertNotNull(after.getCurrentSlaClock().getFirstRespondedAt(),
                "2回目ラウンドの初回応答が記録されること");
        assertEquals(reopened.getFirstResponseAt(), after.getFirstResponseAt(),
                "本体の初回応答日時は1回目のまま上書きしない");
    }

    @Test
    @DisplayName("詳細に状態変更履歴と変更理由メモが含まれること (#336)")
    void detailIncludesStateEventHistoryWithReason() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("OTHER")
                .priority("P2")
                .subject("履歴表示テスト")
                .description("変更理由の表示確認")
                .build(), 100L, false, null);
        Long reqId = created.getId();
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS")
                        .reason("担当を割り当てて着手").version(0).build(),
                100L, "INTERNAL_USER", "管理者");
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("WAITING_CUSTOMER")
                        .reason("QA9-顧客に確認中").version(1).build(),
                100L, "INTERNAL_USER", "管理者");

        ServiceRequestDto detail = serviceRequestService.getInternalDetail(reqId);

        assertEquals(3, detail.getStateEvents().size(), "起票+変更2件");
        assertNull(detail.getStateEvents().get(0).getFromStatus());
        assertEquals("RECEIVED", detail.getStateEvents().get(0).getToStatus());
        assertEquals("IN_PROGRESS", detail.getStateEvents().get(2).getFromStatus());
        assertEquals("WAITING_CUSTOMER", detail.getStateEvents().get(2).getToStatus());
        assertEquals("QA9-顧客に確認中", detail.getStateEvents().get(2).getReason());
        assertEquals("管理者", detail.getStateEvents().get(2).getActorName());
        assertNotNull(detail.getStateEvents().get(2).getCreatedAt());
        // 一覧では履歴を読まない（行ごとのquery回避）。
        assertTrue(serviceRequestService.searchInternalRequests(1, 10, null, null, null, null, testCustomer.getId())
                .getRecords().stream().allMatch(r -> r.getStateEvents() == null || r.getStateEvents().isEmpty()));
    }

    @Test
    @DisplayName("担当者だけの部分更新で他の項目を消さず、明示nullで未割当に戻せること (#333)")
    void partialUpdateAssignsOwnerWithoutWipingOtherFields() throws Exception {
        SysUser ownerA = SysUser.builder().username("owner_a_333").password("pass123")
                .realName("担当A").role("営業").status(1).build();
        sysUserMapper.insert(ownerA);
        // 担当Bは管理者にする。組織未割当のマネージャーは顧客scope外で割当不可のため（#333）。
        SysUser ownerB = SysUser.builder().username("owner_b_333").password("pass123")
                .realName("担当B").role("管理者").status(1).build();
        sysUserMapper.insert(ownerB);
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("CONTRACT").priority("P1")
                .subject("部分更新テスト").description("本文は保持される").ownerUserId(ownerA.getId())
                .build(), 100L, false, null);
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        serviceRequestService.updateRequest(created.getId(), mapper.readValue(
                "{\"ownerUserId\":" + ownerB.getId() + ",\"version\":0}", ServiceRequestUpdateRequest.class));
        ServiceRequestDto afterAssign = serviceRequestService.getInternalDetail(created.getId());
        assertEquals(ownerB.getId(), afterAssign.getOwnerUserId());
        assertEquals("担当B", afterAssign.getOwnerUserName());
        assertEquals("部分更新テスト", afterAssign.getSubject(), "未送信の件名を消さない");
        assertEquals("本文は保持される", afterAssign.getDescription());
        assertEquals("CONTRACT", afterAssign.getCategory());
        assertEquals("P1", afterAssign.getPriority());

        serviceRequestService.updateRequest(created.getId(), mapper.readValue(
                "{\"subject\":\"新しい件名\",\"version\":1}", ServiceRequestUpdateRequest.class));
        ServiceRequestDto afterSubject = serviceRequestService.getInternalDetail(created.getId());
        assertEquals("新しい件名", afterSubject.getSubject());
        assertEquals(ownerB.getId(), afterSubject.getOwnerUserId(), "未送信の担当者を消さない");

        serviceRequestService.updateRequest(created.getId(), mapper.readValue(
                "{\"ownerUserId\":null,\"version\":2}", ServiceRequestUpdateRequest.class));
        assertNull(serviceRequestService.getInternalDetail(created.getId()).getOwnerUserId());

        BusinessException blank = assertThrows(BusinessException.class, () ->
                serviceRequestService.updateRequest(created.getId(), mapper.readValue(
                        "{\"subject\":\"  \",\"version\":3}", ServiceRequestUpdateRequest.class)));
        assertEquals(400, blank.getCode());
    }

    @Test
    @DisplayName("内部メモ（INTERNAL）がポータルDTOから完全に除外されること")
    void testCommentVisibilitySeparation() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("QUALITY")
                .priority("P2")
                .subject("納品物の品質について")
                .description("成果物のフォーマット確認")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);
        Long reqId = created.getId();

        // 内部メモ投稿
        serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("社内共有: 次回請求で割引を検討").visibility("INTERNAL").build(),
                100L, "INTERNAL_USER", "営業マネージャー", false);

        // ポータル公開コメント投稿
        serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("ご指摘ありがとうございます。修正版を準備中です。").visibility("PORTAL_VISIBLE").build(),
                100L, "INTERNAL_USER", "営業担当", false);

        // 内部詳細では両方のコメントが取得できる
        ServiceRequestDto internalDto = serviceRequestService.getInternalDetail(reqId);
        assertEquals(2, internalDto.getComments().size());

        // ポータル詳細では PORTAL_VISIBLE のみ取得でき、INTERNALメモは含まれない
        PortalServiceRequestDto portalDto = serviceRequestService.getPortalDetail(reqId, testCustomer.getId());
        assertEquals(1, portalDto.getComments().size());
        assertEquals("ご指摘ありがとうございます。修正版を準備中です。", portalDto.getComments().get(0).getCommentText());
    }

    @Test
    @DisplayName("社内限定の問い合わせでは返信の既定が社内限定になり、公開返信でも初回応答にならないこと (#360)")
    void internalOnlyRequestReplyDefaultsToInternalAndDoesNotCountAsFirstResponse() {
        ServiceRequest created = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("OTHER").priority("P2")
                .subject("社内限定の問い合わせ").description("ポータル対象外")
                .build(), 100L, false, null);
        Long reqId = created.getId();
        // test profile の公開開始時刻（2000-01-01）より前に作成された社内起票として扱う。
        jdbcTemplate.update("UPDATE t_service_request SET created_at = ? WHERE id = ?",
                LocalDateTime.of(1999, 1, 1, 0, 0), reqId);
        assertEquals(Boolean.FALSE, serviceRequestService.getInternalDetail(reqId).getPortalVisible());

        // 公開範囲を指定しない返信は社内限定メモになり、初回応答にもならない。
        var defaulted = serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("既定の返信").build(),
                100L, "INTERNAL_USER", "管理者", false);
        assertEquals("INTERNAL", defaulted.getVisibility());
        ServiceRequestDto afterDefault = serviceRequestService.getInternalDetail(reqId);
        assertNull(afterDefault.getFirstResponseAt());
        assertNull(afterDefault.getCurrentSlaClock().getFirstRespondedAt());

        // 明示的に公開返信を選んでも、顧客に届かない間は初回応答として記録しない。
        var explicit = serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("公開設定の返信")
                        .visibility("PORTAL_VISIBLE").build(),
                100L, "INTERNAL_USER", "管理者", false);
        assertEquals("PORTAL_VISIBLE", explicit.getVisibility());
        ServiceRequestDto afterExplicit = serviceRequestService.getInternalDetail(reqId);
        assertNull(afterExplicit.getFirstResponseAt(), "顧客に届いていない返信で初回応答を達成にしない");
        assertNull(afterExplicit.getCurrentSlaClock().getFirstRespondedAt());

        // 未知の公開範囲は保存せず400にする（バッジ側で公開扱いになるのを防ぐ）。
        BusinessException invalid = assertThrows(BusinessException.class, () ->
                serviceRequestService.addComment(reqId,
                        ServiceCommentCreateRequest.builder().commentText("不正な公開範囲")
                                .visibility("PUBLIC").build(),
                        100L, "INTERNAL_USER", "管理者", false));
        assertEquals(400, invalid.getCode());

        // ポータル対象の問い合わせでは従来どおり公開返信が既定で、初回応答が記録される。
        ServiceRequest visible = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("OTHER").priority("P2")
                .subject("ポータル対象の問い合わせ").description("公開範囲内")
                .build(), 100L, false, null);
        var visibleReply = serviceRequestService.addComment(visible.getId(),
                ServiceCommentCreateRequest.builder().commentText("顧客向け返信").build(),
                100L, "INTERNAL_USER", "管理者", false);
        assertEquals("PORTAL_VISIBLE", visibleReply.getVisibility());
        assertNotNull(serviceRequestService.getInternalDetail(visible.getId()).getFirstResponseAt());
    }

    @Test
    @DisplayName("顧客ポータルからの返信時に WAITING_CUSTOMER が自動的に IN_PROGRESS に復帰すること")
    void testPortalReplyResumesWaitingCustomer() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("BILLING")
                .priority("P2")
                .subject("請求書再発行依頼")
                .description("先月分の請求書PDFを再送してほしい")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);
        Long reqId = created.getId();

        // WAITING_CUSTOMER に変更
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(0).build(),
                100L, "INTERNAL_USER", "営業担当");
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("WAITING_CUSTOMER").reason("送付先確認中").version(1).build(),
                100L, "INTERNAL_USER", "営業担当");

        assertEquals("WAITING_CUSTOMER", serviceRequestService.getInternalDetail(reqId).getStatus());

        // ポータル利用者からの返信コメント
        serviceRequestService.addComment(reqId,
                ServiceCommentCreateRequest.builder().commentText("送付先アドレスは billing@example.com です。").build(),
                200L, "PORTAL_USER", "顧客担当者B", true);

        // 自動的に IN_PROGRESS へ復帰していること
        ServiceRequestDto updated = serviceRequestService.getInternalDetail(reqId);
        assertEquals("IN_PROGRESS", updated.getStatus());
        assertEquals("RUNNING", updated.getCurrentSlaClock().getStatus());
    }

    @Test
    @DisplayName("CSAT評価回答が解決後1回のみ可能で、二重回答が409拒否されること")
    void testCsatSubmissionAndDuplicateGuard() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("OTHER")
                .priority("P3")
                .subject("お問い合わせ")
                .description("仕様についての質問")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);
        Long reqId = created.getId();

        // 未解決状態でのCSATは拒否 (400)
        PortalCsatCreateRequest csatReq = PortalCsatCreateRequest.builder()
                .score(5)
                .feedbackComment("大変満足です")
                .build();
        assertThrows(BusinessException.class, () ->
                serviceRequestService.submitCsat(reqId, csatReq, testCustomer.getId(), 200L));

        // 解決状態へ遷移
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(0).build(),
                100L, "INTERNAL_USER", "営業担当");
        serviceRequestService.changeStatus(reqId,
                ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").version(1).build(),
                100L, "INTERNAL_USER", "営業担当");

        // 1回目のCSAT回答は成功
        serviceRequestService.submitCsat(reqId, csatReq, testCustomer.getId(), 200L);

        CustomerCsat csat = csatMapper.selectOne(
                new LambdaQueryWrapper<CustomerCsat>().eq(CustomerCsat::getServiceRequestId, reqId)
        );
        assertNotNull(csat);
        assertEquals(5, csat.getScore());
        assertEquals("大変満足です", csat.getFeedbackComment());

        // 2回目のCSAT回答は二重回答として 409 拒否されること
        BusinessException ex = assertThrows(BusinessException.class, () ->
                serviceRequestService.submitCsat(reqId, csatReq, testCustomer.getId(), 200L));
        assertEquals(409, ex.getCode());
    }

    @Test
    @DisplayName("他社顧客のリクエスト詳細アクセスが404拒否されること (IDOR防止)")
    void testOtherCustomerAccessDenied() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("CONTRACT")
                .priority("P1")
                .subject("顧客Aのリクエスト")
                .description("機密内容")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(req, 100L, false, null);
        Long reqId = created.getId();

        Long otherCustomerId = testCustomer.getId() + 999L;

        // 他社顧客IDでポータル詳細を取得しようとすると 404 拒否されること
        assertThrows(BusinessException.class, () ->
                serviceRequestService.getPortalDetail(reqId, otherCustomerId));
    }

    @Test
    @DisplayName("無効な流入チャネル（INVALID_CHANNEL）での起票が400拒否されること")
    void testCreateRequest_invalidChannel() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("CONTRACT")
                .priority("P1")
                .channel("INVALID_CHANNEL")
                .subject("チャネル不正テスト")
                .description("無効なチャネル指定")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(req, 100L, false, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.serviceDesk.invalidChannel", ex.getMessage());
    }

    @Test
    @DisplayName("ポータル起票時はチャネル指定が無視されてPORTALが強制され、担当者IDがnullに初期化されること")
    void testCreateRequest_portalChannelForced() {
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .channel("PHONE")
                .ownerUserId(999L)
                .subject("ポータル経由の起票")
                .description("ポータルチャネル強制テスト")
                .build();

        ServiceRequest created = serviceRequestService.createRequest(req, 200L, true, null);
        assertNotNull(created.getId());
        assertEquals("PORTAL", created.getChannel(), "ポータル経由起票ではchannelがPORTALに強制されること");
        assertNull(created.getOwnerUserId(), "ポータル経由起票ではownerUserIdがnullに強制されること");
    }

    @Test
    @DisplayName("有効なSLAポリシーが存在しない場合（INACTIVE）に起票が400で拒否され、レコードがロールバックされること")
    void testCreateRequest_missingActivePolicyRollback() {
        ServiceSlaPolicy p0Policy = slaPolicyMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaPolicy>().eq(ServiceSlaPolicy::getPriority, "P0")
        );
        assertNotNull(p0Policy);
        p0Policy.setStatus("INACTIVE");
        slaPolicyMapper.updateById(p0Policy);

        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P0")
                .subject("SLAポリシー未定義テスト")
                .description("フェイルクローズテスト")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(req, 100L, false, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.serviceDesk.slaPolicyNotFound", ex.getMessage());

        Long countReq = serviceRequestMapper.selectCount(
                new LambdaQueryWrapper<ServiceRequest>().eq(ServiceRequest::getSubject, "SLAポリシー未定義テスト")
        );
        assertEquals(0L, countReq, "リクエスト作成トランザクションがロールバックされレコードが残らないこと");
    }

    @Test
    @DisplayName("月次リクエスト採番が9999件上限で正常発行され、上限超過時に400拒否されること")
    void testCreateRequest_sequence9999BoundaryAndOverflow() {
        String currentMonth = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        sequenceMapper.insertInitialIfAbsent(currentMonth);
        sequenceMapper.updateCurrentVal(currentMonth, 9998);

        ServiceRequestCreateRequest req1 = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .subject("9999件目テスト")
                .description("境界値テスト")
                .build();

        ServiceRequest created1 = serviceRequestService.createRequest(req1, 100L, false, null);
        assertEquals("REQ-" + currentMonth + "-9999", created1.getRequestNo());

        // 次の起票で9999件超過エラー(400)が発生すること
        ServiceRequestCreateRequest req2 = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .subject("10000件目超過テスト")
                .description("上限超過テスト")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(req2, 100L, false, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.serviceDesk.monthlySequenceExceeded", ex.getMessage());
    }

    @Test
    @DisplayName("担当者指定の検証（存在性・有効性・社内対象ロール管理者/営業/マネージャーのみ許可）")
    void testCreateRequest_ownerUserValidation() {
        // 1. 存在しないユーザーID
        ServiceRequestCreateRequest reqNonexistent = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .ownerUserId(888888L)
                .subject("担当者検証-存在しない")
                .description("テスト")
                .build();
        BusinessException ex1 = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(reqNonexistent, 100L, false, null));
        assertEquals(400, ex1.getCode());
        assertEquals("error.serviceDesk.assigneeNotAllowed", ex1.getMessage());

        // 2. 無効化されたユーザー (status = 0)
        SysUser inactiveUser = SysUser.builder()
                .username("inactive_sales")
                .password("pass123")
                .realName("無効営業")
                .role("営業")
                .status(0)
                .build();
        sysUserMapper.insert(inactiveUser);

        ServiceRequestCreateRequest reqInactive = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .ownerUserId(inactiveUser.getId())
                .subject("担当者検証-無効ユーザー")
                .description("テスト")
                .build();
        BusinessException ex2 = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(reqInactive, 100L, false, null));
        assertEquals(400, ex2.getCode());
        assertEquals("error.serviceDesk.assigneeNotAllowed", ex2.getMessage());

        // 3. 対象外ロール (HR)
        SysUser hrUser = SysUser.builder()
                .username("hr_user")
                .password("pass123")
                .realName("人事担当")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hrUser);

        ServiceRequestCreateRequest reqHr = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .ownerUserId(hrUser.getId())
                .subject("担当者検証-対象外ロール")
                .description("テスト")
                .build();
        BusinessException ex3 = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(reqHr, 100L, false, null));
        assertEquals(400, ex3.getCode());
        assertEquals(ex2.getMessage(), ex3.getMessage());

        // 4. 有効な営業担当者 (営業) -> 成功
        SysUser salesUser = SysUser.builder()
                .username("valid_sales")
                .password("pass123")
                .realName("有効営業")
                .role("営業")
                .status(1)
                .build();
        sysUserMapper.insert(salesUser);

        ServiceRequestCreateRequest reqValid = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P2")
                .ownerUserId(salesUser.getId())
                .subject("担当者検証-有効営業")
                .description("テスト")
                .build();
        ServiceRequest created = serviceRequestService.createRequest(reqValid, 100L, false, null);
        assertEquals(salesUser.getId(), created.getOwnerUserId());
    }

    @Test
    @DisplayName("別tenant担当者はcreate/updateで同一safe errorとなりrequestを変更しない")
    void ownerFromAnotherTenantIsRejectedWithoutDisclosureOrMutation() {
        SysUser foreign = new SysUser();
        foreign.setTenantId("another-tenant");
        foreign.setUsername("foreign_owner");
        foreign.setPassword("pass123");
        foreign.setRealName("他社限定名-DO-NOT-LEAK");
        foreign.setRole("営業");
        foreign.setStatus(1);
        sysUserMapper.insert(foreign);

        ServiceRequestCreateRequest create = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("SYSTEM").priority("P2")
                .subject("tenant境界create").description("test").ownerUserId(foreign.getId()).build();
        BusinessException createError = assertThrows(BusinessException.class,
                () -> serviceRequestService.createRequest(create, 100L, false, null));
        assertEquals(400, createError.getCode());
        assertEquals("error.serviceDesk.assigneeNotAllowed", createError.getMessage());
        assertTrue(!createError.getMessage().contains("DO-NOT-LEAK"));
        assertEquals(0L, serviceRequestMapper.selectCount(new LambdaQueryWrapper<ServiceRequest>()
                .eq(ServiceRequest::getSubject, "tenant境界create")));

        ServiceRequestCreateRequest validCreate = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("SYSTEM").priority("P2")
                .subject("update対象").description("before").build();
        ServiceRequest saved = serviceRequestService.createRequest(validCreate, 100L, false, null);
        ServiceRequestUpdateRequest update = ServiceRequestUpdateRequest.builder()
                .category(saved.getCategory()).priority(saved.getPriority()).subject("after")
                .description("after").ownerUserId(foreign.getId()).version(saved.getVersion()).build();
        BusinessException updateError = assertThrows(BusinessException.class,
                () -> serviceRequestService.updateRequest(saved.getId(), update));
        assertEquals(createError.getMessage(), updateError.getMessage());
        ServiceRequest unchanged = serviceRequestMapper.selectByIdAndTenant(saved.getId(), "default");
        assertEquals("update対象", unchanged.getSubject());
        assertEquals(saved.getVersion(), unchanged.getVersion());
        assertNull(unchanged.getOwnerUserId());
    }

    /**
     * RB-POSTLAUNCH review P2-1: ポータル起票（isPortal）では、存在しない要員と顧客の契約に就いていない要員を同じ key で
     * 拒否し、社外の利用者に要員IDの存在を判別させない（controller の検証を通らない経路でも service 境界で同じ秘匿を保つ）。
     * 社内起票は従来どおり理由を区別する。
     */
    @Test
    @DisplayName("ポータル起票では存在しない要員と自社契約の無い要員を同じkeyで拒否し社内起票は区別する")
    void testPortalCreateDoesNotRevealEngineerExistence() {
        Engineer noContract = Engineer.builder().tenantId("default").fullName("契約の無い要員")
                .status("稼動中").employmentType("正社員").build();
        engineerMapper.insert(noContract);
        long missingId = noContract.getId() + 1_000_000L;

        BusinessException missing = assertThrows(BusinessException.class,
                () -> serviceRequestService.createRequest(engineerRequest(missingId), 100L, true, 1L));
        BusinessException notOwn = assertThrows(BusinessException.class,
                () -> serviceRequestService.createRequest(engineerRequest(noContract.getId()), 100L, true, 1L));
        assertEquals(400, missing.getCode());
        assertEquals(missing.getCode(), notOwn.getCode());
        assertEquals("error.serviceDesk.portalEngineerNotOnOwnContract", missing.getMessageKey());
        assertEquals(missing.getMessageKey(), notOwn.getMessageKey());

        BusinessException internalMissing = assertThrows(BusinessException.class,
                () -> serviceRequestService.createRequest(engineerRequest(missingId), 100L, false, null));
        BusinessException internalNotOnContract = assertThrows(BusinessException.class,
                () -> serviceRequestService.createRequest(engineerRequest(noContract.getId()), 100L, false, null));
        assertEquals("error.serviceDesk.engineerNotFound", internalMissing.getMessageKey());
        assertEquals("error.serviceDesk.engineerNotOnCustomerContract", internalNotOnContract.getMessageKey());
    }

    /**
     * #333 M1: service-desk menuが無い営業は、起票時指定でも更新割当でも担当にできず、
     * 候補（顧客文脈・文脈なし）にも出ない。管理者はmenuをbypassして割当できる。
     * menu行の削除はテストtransaction内で行い、終了時にrollbackされる。
     */
    @Test
    @DisplayName("menu適格性が無い担当者は起票・割当・候補のいずれでも対象にならないこと (#333)")
    void ownerWithoutServiceDeskMenuIsRejectedOnCreateUpdateAndOptions() throws Exception {
        SysUser sales = SysUser.builder().tenantId("default").username("menu_revoked_sales_333")
                .password("pass123").realName("menu無し営業333").role("営業").status(1).build();
        sysUserMapper.insert(sales);
        SysUser admin = SysUser.builder().tenantId("default").username("menu_admin_333")
                .password("pass123").realName("管理者333").role("管理者").status(1).build();
        sysUserMapper.insert(admin);
        jdbcTemplate.update("DELETE FROM t_role_menu WHERE role = '営業' "
                + "AND menu_id = (SELECT id FROM m_menu WHERE menu_key = 'service-desk')");

        BusinessException createError = assertThrows(BusinessException.class, () ->
                serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                        .customerId(testCustomer.getId()).category("SYSTEM").priority("P2")
                        .subject("menu無し担当の起票").description("test")
                        .ownerUserId(sales.getId()).build(), 100L, false, null));
        assertEquals(400, createError.getCode());
        assertEquals("error.serviceDesk.assigneeNotAllowed", createError.getMessage());

        ServiceRequest saved = serviceRequestService.createRequest(ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("SYSTEM").priority("P2")
                .subject("割当対象").description("before").build(), 100L, false, null);
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        BusinessException updateError = assertThrows(BusinessException.class, () ->
                serviceRequestService.updateRequest(saved.getId(), mapper.readValue(
                        "{\"ownerUserId\":" + sales.getId() + ",\"version\":0}",
                        ServiceRequestUpdateRequest.class)));
        assertEquals("error.serviceDesk.assigneeNotAllowed", updateError.getMessage());
        assertNull(serviceRequestMapper.selectByIdAndTenant(saved.getId(), "default").getOwnerUserId());

        assertTrue(serviceRequestService.ownerOptions(testCustomer.getId()).stream()
                .noneMatch(o -> o.id().equals(sales.getId())), "顧客文脈の候補にmenu無し営業を出さない");
        assertTrue(serviceRequestService.ownerOptions(null).stream()
                .noneMatch(o -> o.id().equals(sales.getId())), "文脈なし候補にもmenu無し営業を出さない");
        assertTrue(serviceRequestService.ownerOptions(testCustomer.getId()).stream()
                .anyMatch(o -> o.id().equals(admin.getId())), "管理者は候補に出る");

        serviceRequestService.updateRequest(saved.getId(), mapper.readValue(
                "{\"ownerUserId\":" + admin.getId() + ",\"version\":0}",
                ServiceRequestUpdateRequest.class));
        assertEquals(admin.getId(),
                serviceRequestMapper.selectByIdAndTenant(saved.getId(), "default").getOwnerUserId());
    }

    /**
     * #333 M2: 既存の紐付け（他顧客の担当者・案件、顧客契約に無い要員）に不整合が残っていても、
     * 未変更のまま担当者・件名だけを修正できる。変更した紐付けだけは従来どおり検証する。
     */
    @Test
    @DisplayName("既存紐付けが不整合でも未変更なら担当・件名を修正でき変更項目だけ検証すること (#333)")
    void partialUpdateExemptsUnchangedInconsistentLinks() throws Exception {
        Customer other = new Customer();
        other.setTenantId("default");
        other.setCompanyName("他顧客M2");
        customerMapper.insert(other);
        CustomerContact otherContact = CustomerContact.builder()
                .customerId(other.getId()).name("他顧客担当者").validFrom(java.time.LocalDate.now().minusYears(1)).build();
        contactMapper.insert(otherContact);
        CustomerContact otherContact2 = CustomerContact.builder()
                .customerId(other.getId()).name("他顧客担当者2").validFrom(java.time.LocalDate.now().minusYears(1)).build();
        contactMapper.insert(otherContact2);
        Project otherProject = Project.builder()
                .projectName("他顧客案件M2").customerId(other.getId()).build();
        projectMapper.insert(otherProject);
        Engineer noContract = Engineer.builder().tenantId("default").fullName("契約無し要員M2")
                .status("稼動中").employmentType("正社員").build();
        engineerMapper.insert(noContract);
        Engineer noContract2 = Engineer.builder().tenantId("default").fullName("契約無し要員M2-2")
                .status("稼動中").employmentType("正社員").build();
        engineerMapper.insert(noContract2);
        SysUser sales = SysUser.builder().tenantId("default").username("m2_owner_333")
                .password("pass123").realName("M2担当").role("営業").status(1).build();
        sysUserMapper.insert(sales);

        // 起票検証を通らない既存不整合データを直接入れる。
        ServiceRequest legacy = ServiceRequest.builder()
                .tenantId("default").requestNo("REQ-M2-LEGACY")
                .customerId(testCustomer.getId()).contactId(otherContact.getId())
                .projectId(otherProject.getId()).engineerId(noContract.getId())
                .category("SYSTEM").priority("P2").channel("INTERNAL")
                .subject("既存不整合").description("本文").status("RECEIVED")
                .reopenCount(0).version(0).build();
        serviceRequestMapper.insert(legacy);
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        // 件名だけの修正（紐付けは未送信）
        serviceRequestService.updateRequest(legacy.getId(), mapper.readValue(
                "{\"subject\":\"件名修正\",\"version\":0}", ServiceRequestUpdateRequest.class));
        // 担当者だけの割当
        serviceRequestService.updateRequest(legacy.getId(), mapper.readValue(
                "{\"ownerUserId\":" + sales.getId() + ",\"version\":1}",
                ServiceRequestUpdateRequest.class));
        // 未変更の紐付けを同値で再送しても免除される
        serviceRequestService.updateRequest(legacy.getId(), mapper.readValue(
                "{\"contactId\":" + otherContact.getId() + ",\"subject\":\"同値再送\",\"version\":2}",
                ServiceRequestUpdateRequest.class));
        ServiceRequest after = serviceRequestMapper.selectByIdAndTenant(legacy.getId(), "default");
        assertEquals("同値再送", after.getSubject());
        assertEquals(sales.getId(), after.getOwnerUserId());
        assertEquals(otherContact.getId(), after.getContactId(), "未変更の紐付けは保持される");

        // 変更した担当者は検証される（他顧客の担当者への変更は拒否）
        BusinessException contactError = assertThrows(BusinessException.class, () ->
                serviceRequestService.updateRequest(legacy.getId(), mapper.readValue(
                        "{\"contactId\":" + otherContact2.getId() + ",\"version\":3}",
                        ServiceRequestUpdateRequest.class)));
        assertEquals("error.serviceDesk.contactCustomerMismatch", contactError.getMessage());
        // 変更した要員も検証される（顧客契約に無い要員への変更は拒否）
        BusinessException engineerError = assertThrows(BusinessException.class, () ->
                serviceRequestService.updateRequest(legacy.getId(), mapper.readValue(
                        "{\"engineerId\":" + noContract2.getId() + ",\"version\":3}",
                        ServiceRequestUpdateRequest.class)));
        assertEquals("error.serviceDesk.engineerNotOnCustomerContract", engineerError.getMessage());
        assertEquals(3, serviceRequestMapper.selectByIdAndTenant(legacy.getId(), "default").getVersion(),
                "拒否された更新でversionが進まない");
    }

    private ServiceRequestCreateRequest engineerRequest(long engineerId) {
        return ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId()).category("SYSTEM").priority("P2")
                .subject("要員について").description("test").engineerId(engineerId).build();
    }
}
