package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** A1: 可視性、field masking、差戻し再申請表示の直接回帰。 */
@ExtendWith(MockitoExtension.class)
class ApprovalViewServiceImplTest {
    @Mock ApprovalRequestMapper requestMapper;
    @Mock ApprovalActionMapper actionMapper;
    @Mock ApprovalDelegationMapper delegationMapper;
    @Mock AuthorizationService authorizationService;
    @Mock Authentication authentication;

    private ApprovalViewServiceImpl service;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void setUp() throws Exception {
        AccountingTenantContextHolder.setTenantId("default");
        service = new ApprovalViewServiceImpl(requestMapper, actionMapper, delegationMapper,
                objectMapper, authorizationService);
        lenient().when(actionMapper.selectList(any())).thenReturn(List.of());
        lenient().when(delegationMapper.selectList(any())).thenReturn(List.of());
        lenient().when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);
        lenient().when(authorizationService.isAllowed(any(), eq("payroll.view"))).thenReturn(false);
        lenient().when(authorizationService.isAllowed(any(), eq("bp-company.view"))).thenReturn(false);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void approverWithoutCostPermission_seesChangedOnlyAndNeverRawValues() throws Exception {
        ApprovalRequest request = request("in_review", 20L,
                "{\"cost\":{\"label\":\"原価\",\"before\":100,\"after\":200,\"changed\":true},\"title\":{\"label\":\"件名\",\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(1L, "default")).thenReturn(request);

        var view = service.detail(1L, 20L, "営業", authentication);

        assertThat(view.diff()).anyMatch(d -> d.field().equals("cost") && d.masked()
                && d.before() == null && d.after() == null && d.changed());
        assertThat(view.diff()).anyMatch(d -> d.field().equals("title") && !d.masked()
                && "A".equals(d.before()) && "B".equals(d.after()));
        assertThat(view.canApprove()).isTrue();
    }

    @Test
    void bankAccountFieldは営業とマネージャーでマスクされ管理者で表示される() throws Exception {
        ApprovalRequest request = request("in_review", 20L,
                "{\"bankAccount\":{\"label\":\"口座番号\",\"before\":\"123\",\"after\":\"456\",\"changed\":true}}");
        when(requestMapper.selectByIdAndTenant(4L, "default")).thenReturn(request);

        when(authorizationService.isAllowed(authentication, "bp-company.bank-account.view"))
                .thenReturn(false);
        var salesView = service.detail(4L, 20L, "営業", authentication);
        var managerView = service.detail(4L, 20L, "マネージャー", authentication);
        assertThat(salesView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && d.masked() && d.before() == null && d.after() == null && d.changed());
        assertThat(managerView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && d.masked() && d.before() == null && d.after() == null && d.changed());

        when(authorizationService.isAllowed(authentication, "bp-company.bank-account.view"))
                .thenReturn(true);
        var adminView = service.detail(4L, 20L, "管理者", authentication);
        assertThat(adminView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && !d.masked() && "123".equals(d.before()) && "456".equals(d.after()));
    }

    @Test
    void returnedRequest_isVisibleToApplicantAndCanBeResubmitted() throws Exception {
        ApprovalRequest request = request("returned", 10L, "{\"title\":{\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(2L, "default")).thenReturn(request);

        var view = service.detail(2L, 10L, "営業", authentication);

        assertThat(view.canResubmit()).isTrue();
        assertThat(view.canWithdraw()).isTrue();
        assertThat(view.canApprove()).isFalse();
    }

    @Test
    void conflictRequest_申請者は再申請できるが取り下げはできない() throws Exception {
        // #627: エンジンは競合の再申請を受け付けるのに、画面にボタンが出ていなかった。
        ApprovalRequest request = request("conflict", 10L, "{\"title\":{\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(5L, "default")).thenReturn(request);

        var view = service.detail(5L, 10L, "営業", authentication);

        assertThat(view.canResubmit()).isTrue();
        assertThat(view.canWithdraw()).isFalse();
        assertThat(view.canApprove()).isFalse();
    }

    @Test
    void unrelatedUser_cannotReadRequest() throws Exception {
        when(requestMapper.selectByIdAndTenant(3L, "default"))
                .thenReturn(request("in_review", 10L, "{}"));

        assertThatThrownBy(() -> service.detail(3L, 99L, "営業", authentication))
                .isInstanceOf(BusinessException.class);
    }

    /** ROLE slot所有者ごとの許可組織で組織範囲を判定するscope mock（#743 review）。 */
    private java.util.Map<Long, java.util.Set<Long>> scopeByOwner() {
        com.ses.service.security.OrganizationScopeService scope =
                org.mockito.Mockito.mock(com.ses.service.security.OrganizationScopeService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "organizationScopeService", scope);
        java.util.Map<Long, java.util.Set<Long>> allowed = new java.util.HashMap<>();
        lenient().when(scope.hasFullAccessFor(any())).thenAnswer(inv ->
                !"マネージャー".equals(inv.getArgument(0)));
        lenient().when(scope.allowedOrganizationIdsFor(any(), any(), any())).thenAnswer(inv ->
                allowed.getOrDefault(inv.getArgument(0), java.util.Set.of()));
        lenient().when(scope.allowedDirectUserIdsFor(any(), any(), any()))
                .thenReturn(java.util.Set.of());
        lenient().when(scope.isAllowedUserFor(any(), any(), any(), any())).thenReturn(false);
        return allowed;
    }

    private void addDelegation(Long fromUserId, Long toUserId) {
        // wrapperの条件値を読むためlambda metadataを初期化する（単体テストにはMyBatisが無い）。
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper
                .getTableInfo(com.ses.entity.ApprovalDelegation.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    com.ses.entity.ApprovalDelegation.class);
        }
        com.ses.entity.ApprovalDelegation delegation = new com.ses.entity.ApprovalDelegation();
        delegation.setId(1L);
        delegation.setTenantId("default");
        delegation.setFromUserId(fromUserId);
        delegation.setToUserId(toUserId);
        delegation.setValidFrom(java.time.LocalDate.now().minusDays(1));
        lenient().when(delegationMapper.selectList(any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                    com.ses.entity.ApprovalDelegation> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            // 一覧の委任一括取得（委任先だけの条件）にも返す。
            return values.contains(toUserId) ? List.of(delegation) : List.of();
        });
    }

    @Test
    void 別組織のROLE型マネージャーは詳細を見られず明示指定と本人は見られる() throws Exception {
        // #743: 修正前から審査中の申請（snapshotにROLE slotが残る）でも組織範囲を掛ける。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(99L));

        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThatThrownBy(() -> service.detail(1L, 20L, "マネージャー", authentication))
                .isInstanceOf(BusinessException.class);
        // 本人は従来どおり見られる。
        assertThat(service.detail(1L, 10L, "要員", authentication).applicantId()).isEqualTo(10L);

        // 明示指定（USER）の承認者は組織範囲で絞らない。
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("USER", 10L, 20L));
        assertThat(service.detail(1L, 20L, "マネージャー", authentication).canApprove()).isTrue();

        // 自組織のROLE型マネージャーは見られる。
        allowed.put(20L, java.util.Set.of(42L));
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThat(service.detail(1L, 20L, "マネージャー", authentication).canApprove()).isTrue();
    }

    @Test
    void 代理の詳細可視性と承認操作は委任元の組織範囲で判定する() throws Exception {
        // #743 review: 範囲内の委任元から別組織の者への委任は見えて承認でき、
        // 範囲外の委任元から全社範囲者への委任は見えない。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(42L));
        addDelegation(20L, 30L);
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThat(service.detail(1L, 30L, "マネージャー", authentication).canApprove()).isTrue();

        allowed.put(20L, java.util.Set.of(99L));
        assertThatThrownBy(() -> service.detail(1L, 30L, "営業", authentication))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 候補全員が範囲外の申請は委任を受けていない管理者だけ承認操作が出る() throws Exception {
        // #743 reviewの管理者回退。範囲外候補から委任を受けた管理者には出さない。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(99L));
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThat(service.detail(1L, 40L, "管理者", authentication).canApprove()).isTrue();

        addDelegation(20L, 40L);
        assertThat(service.detail(1L, 40L, "管理者", authentication).canApprove()).isFalse();
    }

    /** snapshotに対象組織が無い旧申請（#787）。申請行のorganizationIdだけが対象組織を持つ。 */
    private ApprovalRequest legacyRequest(Long id, Long organizationId, Long snapshotTarget)
            throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, organizationId,
                List.of(new RouteStepGroup(1, null, List.of(20L),
                        List.of(new com.ses.service.approval.RouteSlot(0, "ROLE",
                                List.of(20L), 1)))),
                snapshotTarget));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-" + id)
                .requestType("quotation.submit").targetType("QUOTATION").targetId(42L)
                .targetVersion(1L).applicantId(10L).organizationId(organizationId)
                .payloadJson("{}").diffJson("{}").routeSnapshotJson(route)
                .status("in_review").currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(id);
        return result;
    }

    @Test
    void snapshotに対象組織が無い既存申請は申請行の組織で範囲判定する() throws Exception {
        // #787: 申請者が別組織（営業）でも、対象組織のマネージャーには詳細・一覧とも見える。
        // 範囲外のマネージャーには従来どおり見えず、snapshotに対象組織がある場合は
        // 申請行の組織よりsnapshotを優先する。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(42L));
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(legacyRequest(1L, 42L, null));
        assertThat(service.detail(1L, 20L, "マネージャー", authentication).canApprove()).isTrue();

        List<ApprovalRequest> rows = List.of(legacyRequest(1L, 42L, null));
        when(requestMapper.selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), any(), any(), any())).thenReturn(rows);
        when(requestMapper.selectByIdsAndTenant(any(), any())).thenReturn(rows);
        var list = service.list("inbox", null, 1, 20, 20L, "マネージャー", authentication);
        assertThat(list.total()).isEqualTo(1L);
        assertThat(list.records()).extracting(r -> r.id()).containsExactly(1L);

        allowed.put(20L, java.util.Set.of(99L));
        assertThatThrownBy(() -> service.detail(1L, 20L, "マネージャー", authentication))
                .isInstanceOf(BusinessException.class);

        // snapshot側の対象組織（99）が申請行（42）より優先される。
        allowed.put(20L, java.util.Set.of(42L));
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(legacyRequest(1L, 42L, 99L));
        assertThatThrownBy(() -> service.detail(1L, 20L, "マネージャー", authentication))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 一覧は組織範囲で隠れる行を除いてからtotalとpagesを計算する() throws Exception {
        // #743 review: 本ページ分だけtotalから引くと、他ページの隠れる行の分だけ
        // 件数・ページ数が実態とずれる。隠れる行がページを跨いでも一致すること。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(42L));
        List<ApprovalRequest> rows = List.of(
                requestWithSlotAndTarget(1L, 99L),
                requestWithSlotAndTarget(2L, 42L),
                requestWithSlotAndTarget(3L, 99L),
                requestWithSlotAndTarget(4L, 42L),
                requestWithSlotAndTarget(5L, 42L));
        when(requestMapper.selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), any(), any(), any())).thenReturn(rows);
        when(requestMapper.selectByIdsAndTenant(any(), any())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(0);
            return rows.stream().filter(row -> ids.contains(row.getId())).toList();
        });

        var firstPage = service.list("inbox", null, 1, 2, 20L, "マネージャー", authentication);
        assertThat(firstPage.total()).isEqualTo(3L);
        assertThat(firstPage.pages()).isEqualTo(2L);
        assertThat(firstPage.records()).extracting(r -> r.id()).containsExactly(2L, 4L);

        var secondPage = service.list("inbox", null, 2, 2, 20L, "マネージャー", authentication);
        assertThat(secondPage.total()).isEqualTo(3L);
        assertThat(secondPage.pages()).isEqualTo(2L);
        assertThat(secondPage.records()).extracting(r -> r.id()).containsExactly(5L);
    }

    /** SQLページング経路のmock: 渡されたpageへ1件・total=1を詰める。 */
    private void stubVisiblePage() throws Exception {
        ApprovalRequest listed = request("in_review", 10L, "{}");
        org.mockito.Mockito.doAnswer(invocation -> {
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<ApprovalRequest> page =
                    invocation.getArgument(0);
            page.setRecords(List.of(listed));
            page.setTotal(1);
            return page;
        }).when(requestMapper).selectVisiblePage(any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), any(), any(), any());
    }

    @Test
    void 一覧はmineと非マネージャー委任なしでは全件取得せずSQLページングを使う() throws Exception {
        // #786: 隠れる行が出得ない閲覧者・viewで可視行を全件読まない。
        // total/pagesは隠す行が無いためSQL側の件数がそのまま除外後件数になる。
        scopeByOwner();
        stubVisiblePage();

        var mine = service.list("mine", null, 1, 20, 20L, "マネージャー", authentication);
        assertThat(mine.total()).isEqualTo(1L);
        assertThat(mine.records()).hasSize(1);

        // 受信箱（inbox）は#1139で自分の番だけに絞るため全件取得経路を使う。
        // 全体表示（inbox-all）は従来どおりSQLページング。
        var inboxAll = service.list("inbox-all", null, 1, 20, 20L, "営業", authentication);
        assertThat(inboxAll.total()).isEqualTo(1L);
        assertThat(inboxAll.records()).hasSize(1);

        var completed = service.list("completed", null, 1, 20, 20L, "HR", authentication);
        assertThat(completed.total()).isEqualTo(1L);

        org.mockito.Mockito.verify(requestMapper, org.mockito.Mockito.never())
                .selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                        any(), any(), any(), any());
    }

    @Test
    void 一覧は非マネージャーでも有効な委任があれば組織範囲で隠す() throws Exception {
        // #786: 代理経由では委任元（マネージャー）の範囲で隠れる行が出得るため
        // 全件取得経路を維持し、範囲外の行はtotalにも数えない。
        java.util.Map<Long, java.util.Set<Long>> allowed = scopeByOwner();
        allowed.put(20L, java.util.Set.of(99L));
        addDelegation(20L, 30L);
        List<ApprovalRequest> rows = List.of(requestWithSlotAndTarget(1L, 42L));
        when(requestMapper.selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), any(), any(), any())).thenReturn(rows);

        var list = service.list("inbox", null, 1, 20, 30L, "営業", authentication);

        assertThat(list.total()).isEqualTo(0L);
        assertThat(list.records()).isEmpty();
        org.mockito.Mockito.verify(requestMapper, org.mockito.Mockito.never())
                .selectVisiblePage(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                        any(), any(), any(), any());
    }

    @Test
    void targetUrlは遷移先画面が実際に読むパラメータを使う() throws Exception {
        // #746: 以前は一律 ?id= で見積・契約などが開かず、注文はリンク自体が無かった。
        java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
        expected.put("QUOTATION", "/quotation?openId=42");
        expected.put("SALES_ORDER", "/sales-order?openId=42");
        expected.put("CONTRACT", "/contract/detail/42");
        expected.put("INVOICE", "/invoice?openId=42");
        expected.put("BP_PAYMENT", "/invoice?tab=bp-payment&bpPaymentId=42");
        expected.put("CHANGE_REQUEST", "/engineer-change-requests?openId=42");
        expected.put("EXPENSE_REQUEST", "/expenses?openId=42");
        expected.put("ACCEPTANCE", "/acceptance?workMonth=2026-11&acceptanceId=42");
        expected.put("LEAVE_REQUEST", "/leave?month=2026-12&leaveId=42");
        expected.put("ATTENDANCE_MONTH", "/work-record/attendance?month=2026-11&engineerId=7");
        expected.put("ALLOCATION_PLAN", "/engineer/detail?id=7");
        expected.put("LIFECYCLE_TASK", "/lifecycle/9");
        expected.put("BP_BANK_ACCOUNT", "/bp-company/5?bankAccountId=42");
        String payload = "{\"workMonth\":\"2026-11\",\"startDate\":\"2026-12-24\","
                + "\"engineerId\":7,\"caseId\":9,\"bpCompanyId\":5}";
        for (var entry : expected.entrySet()) {
            when(requestMapper.selectByIdAndTenant(1L, "default"))
                    .thenReturn(targetRequest(entry.getKey(), 42L, payload));
            assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl())
                    .as(entry.getKey()).isEqualTo(entry.getValue());
        }

        // 月次締めは対象行が無く targetId が null でも導線を出す。
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(targetRequest("MONTHLY_CLOSING", null, "{\"month\":\"2026-11\"}"));
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl())
                .isEqualTo("/monthly-closing");
    }

    @Test
    void 閲覧者が開けない対象の画面はtargetUrlを返さない() throws Exception {
        var menus = org.mockito.Mockito.mock(com.ses.service.security.MenuAccessService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "menuAccessService", menus);
        when(requestMapper.selectByIdAndTenant(1L, "default")).thenReturn(targetRequest("QUOTATION", 42L, "{}"));
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl()).isNull();

        when(menus.canCurrentUserOpenPath("/quotation?openId=42")).thenReturn(true);
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl()).isEqualTo("/quotation?openId=42");
    }

    @Test
    void targetUrlはpayloadの不正な値をURLへ入れない() throws Exception {
        // payloadは汎用申請API経由では申請者が書けるため、形式が合わない値は使わない。
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(targetRequest("ACCEPTANCE", 42L, "{\"workMonth\":\"2026-11&acceptanceId=1\"}"));
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl())
                .isEqualTo("/acceptance?acceptanceId=42");

        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(targetRequest("ALLOCATION_PLAN", 42L, "{\"engineerId\":\"7 OR 1=1\"}"));
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl()).isNull();

        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(targetRequest("UNKNOWN_TYPE", 42L, "{}"));
        assertThat(service.detail(1L, 10L, "営業", authentication).targetUrl()).isNull();
    }

    @Test
    void targetUrlのパラメータを遷移先画面JSが読む() throws Exception {
        // #746 の再発防止: URL側だけ・JS側だけが変わると再び「開かないリンク」になる。
        java.nio.file.Path js = java.nio.file.Path.of("src/main/resources/static/js/modules");
        assertThat(java.nio.file.Files.readString(js.resolve("quotation.js"))).contains("get('openId')");
        assertThat(java.nio.file.Files.readString(js.resolve("sales-order.js"))).contains("get('openId')");
        assertThat(java.nio.file.Files.readString(js.resolve("invoice.js")))
                .contains("get('openId')", "get('bpPaymentId')");
        assertThat(java.nio.file.Files.readString(js.resolve("expense-management.js")))
                .contains("get('openId')", "openExpenseDetail(openId)");
        assertThat(java.nio.file.Files.readString(js.resolve("engineer-change-requests.js")))
                .contains("get('openId')", "loadDetail(openId)");
        assertThat(java.nio.file.Files.readString(js.resolve("acceptance.js")))
                .contains("get('acceptanceId')", "get('workMonth')");
        assertThat(java.nio.file.Files.readString(js.resolve("leave-management.js")))
                .contains("get('month')", "get('leaveId')");
        assertThat(java.nio.file.Files.readString(js.resolve("attendance-management.js")))
                .contains("get('month')", "get('engineerId')");
        assertThat(java.nio.file.Files.readString(js.resolve("bp-company.js")))
                .contains("get('bankAccountId')");
        assertThat(java.nio.file.Files.readString(js.resolve("engineer-detail.js"))).contains("get('id')");
    }

    @Test
    void 一覧と詳細は他組織無効退社者でも申請者と履歴の氏名を返す() throws Exception {
        // #769: 割り当て可能な利用者の一覧（組織scope・有効のみ）で引くと #ID になるため、
        // サーバーが表示専用の照会（状態・組織・論理削除を問わない）で氏名を付ける。
        com.ses.mapper.SysUserMapper sysUserMapper =
                org.mockito.Mockito.mock(com.ses.mapper.SysUserMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sysUserMapper", sysUserMapper);
        com.ses.entity.SysUser applicant = new com.ses.entity.SysUser();
        applicant.setId(10L);
        applicant.setUsername("it.mem4");
        applicant.setRealName("田中 次郎");
        applicant.setStatus(0); // 無効・退社後でも氏名を出す
        com.ses.entity.SysUser approver = new com.ses.entity.SysUser();
        approver.setId(20L);
        approver.setUsername("it.mgr1");
        approver.setRealName("佐藤 部長");
        com.ses.entity.SysUser delegatedFrom = new com.ses.entity.SysUser();
        delegatedFrom.setId(30L);
        delegatedFrom.setUsername("it.mgr0");
        delegatedFrom.setRealName(""); // 氏名が空ならログインIDを出す
        lenient().when(sysUserMapper.selectDisplayNamesByIdsAndTenant(any(), eq("default")))
                .thenReturn(List.of(applicant, approver, delegatedFrom));

        // 詳細: 申請者・履歴の担当者・委任元の氏名
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(request("in_review", 10L, "{}"));
        com.ses.entity.ApprovalAction action = new com.ses.entity.ApprovalAction();
        action.setId(5L);
        action.setRequestId(1L);
        action.setStepNo(1);
        action.setApproverUserId(20L);
        action.setDelegatedFrom(30L);
        action.setAction("APPROVE");
        action.setActedAt(LocalDateTime.now());
        when(actionMapper.selectList(any())).thenReturn(List.of(action));
        var view = service.detail(1L, 20L, "マネージャー", authentication);
        assertThat(view.applicantName()).isEqualTo("田中 次郎");
        assertThat(view.actions()).singleElement().satisfies(a -> {
            assertThat(a.approverName()).isEqualTo("佐藤 部長");
            assertThat(a.delegatedFromName()).isEqualTo("it.mgr0");
        });

        // 一覧（受信箱）: 申請者と現在の承認者の氏名、自分の番か
        ApprovalRequest listed = request("in_review", 10L, "{}");
        when(requestMapper.selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), any(), any(), any())).thenReturn(List.of(listed));
        when(requestMapper.selectByIdsAndTenant(any(), any())).thenReturn(List.of(listed));
        var list = service.list("inbox", null, 1, 20, 20L, "マネージャー", authentication);
        assertThat(list.records()).singleElement().satisfies(r -> {
            assertThat(r.applicantName()).isEqualTo("田中 次郎");
            assertThat(r.currentApproverNames()).containsExactly("佐藤 部長");
            assertThat(r.myTurn()).isTrue();
        });
    }

    @Test
    void 管理者の受信箱は自分の番だけ全体表示では他人の番も承認者付きで出る() throws Exception {
        // #1139: 管理者は全件見えるため、他人の番の申請が受信箱に並んでいた。
        ApprovalRequest mine = requestWithSlot("USER", 10L, 40L);
        ApprovalRequest others = requestWithSlot("USER", 10L, 20L);
        others.setId(2L);
        List<ApprovalRequest> rows = List.of(mine, others);
        when(requestMapper.selectVisibleScopeRows(any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), any(), any(), any())).thenReturn(rows);
        when(requestMapper.selectByIdsAndTenant(any(), any())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(0);
            return rows.stream().filter(row -> ids.contains(row.getId())).toList();
        });

        var inbox = service.list("inbox", null, 1, 20, 40L, "管理者", authentication);
        assertThat(inbox.total()).isEqualTo(1L);
        assertThat(inbox.records()).extracting(r -> r.id()).containsExactly(1L);
        assertThat(inbox.records().get(0).myTurn()).isTrue();

        // 全体表示（監督用）はSQLページングで全件、承認者と自分の番かが見分けられる。
        org.mockito.Mockito.doAnswer(invocation -> {
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<ApprovalRequest> page =
                    invocation.getArgument(0);
            page.setRecords(rows);
            page.setTotal(2);
            return page;
        }).when(requestMapper).selectVisiblePage(any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), any(), any(), any());
        var all = service.list("inbox-all", null, 1, 20, 40L, "管理者", authentication);
        assertThat(all.total()).isEqualTo(2L);
        assertThat(all.records().get(0).myTurn()).isTrue();
        assertThat(all.records().get(1).myTurn()).isFalse();
        assertThat(all.records()).noneMatch(r -> r.myTurnAsDelegate());

        // #1769: 代理として処理できる行は、本人の番と区別して返す。
        addDelegation(20L, 40L);
        var delegated = service.list("inbox-all", null, 1, 20, 40L, "管理者", authentication);
        assertThat(delegated.records().get(0).myTurnAsDelegate()).isFalse();
        assertThat(delegated.records().get(1).myTurn()).isTrue();
        assertThat(delegated.records().get(1).myTurnAsDelegate()).isTrue();
        assertThat(all.records().get(1).currentApproverNames()).containsExactly("#20");
    }

    private ApprovalRequest targetRequest(String targetType, Long targetId, String payloadJson)
            throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, 1L,
                List.of(new RouteStepGroup(1, null, List.of(20L)))));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-1").requestType("test.request")
                .targetType(targetType).targetId(targetId).targetVersion(1L).applicantId(10L)
                .organizationId(1L).payloadJson(payloadJson).diffJson("{}").routeSnapshotJson(route)
                .status("in_review").currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(1L);
        return result;
    }

    private ApprovalRequest requestWithSlot(String approverType, Long applicantId, Long approverId)
            throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, null,
                List.of(new RouteStepGroup(1, null, List.of(approverId),
                        List.of(new com.ses.service.approval.RouteSlot(0, approverType,
                                List.of(approverId), 1)))),
                42L));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-1").requestType("leave.request")
                .targetType("LEAVE_REQUEST").targetId(42L).targetVersion(1L).applicantId(applicantId)
                .payloadJson("{}").diffJson("{}").routeSnapshotJson(route)
                .status("in_review").currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(1L);
        return result;
    }

    private ApprovalRequest requestWithSlotAndTarget(Long id, Long targetOrganizationId)
            throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, null,
                List.of(new RouteStepGroup(1, null, List.of(20L),
                        List.of(new com.ses.service.approval.RouteSlot(0, "ROLE",
                                List.of(20L), 1)))),
                targetOrganizationId));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-" + id)
                .requestType("leave.request").targetType("LEAVE_REQUEST").targetId(42L)
                .targetVersion(1L).applicantId(10L).payloadJson("{}").diffJson("{}")
                .routeSnapshotJson(route).status("in_review").currentStep(1)
                .requestedAt(LocalDateTime.now()).version(0).tenantId("default").build();
        result.setId(id);
        return result;
    }

    private ApprovalRequest request(String status, Long applicantId, String diff) throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, 1L,
                List.of(new RouteStepGroup(1, null, List.of(20L)))));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-1").requestType("CONTRACT")
                .targetType("CONTRACT").targetId(42L).targetVersion(1L).applicantId(applicantId)
                .organizationId(1L).payloadJson("{\"cost\":100}").diffJson(diff).routeSnapshotJson(route)
                .status(status).currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(1L);
        return result;
    }
}
