package com.ses.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.BaseIntegrationTest;
import com.ses.common.exception.BusinessException;
import com.ses.entity.*;
import com.ses.mapper.AssetEventMapper;
import com.ses.mapper.AssetLostIncidentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithMockUser;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Asset / Assignment / Inventory / License Service Tests")
class AssetServiceTest extends BaseIntegrationTest {

    @Autowired
    private AssetService assetService;

    @Autowired
    private AssetAssignmentService assetAssignmentService;

    @Autowired
    private AssetEventService assetEventService;

    @Autowired
    private AssetInventoryService assetInventoryService;

    @Autowired
    private AssetLostIncidentService assetLostIncidentService;

    @Autowired
    private AssetLostIncidentMapper assetLostIncidentMapper;

    @Autowired
    private AssetEventMapper assetEventMapper;

    @Autowired
    private DocumentMapper documentMapper;

    @Autowired
    private DocumentLinkMapper documentLinkMapper;

    @Autowired
    private NotificationMapper notificationMapper;

    @Autowired
    private ExternalAccountService externalAccountService;

    @Autowired
    private LicenseService licenseService;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private AssetMapper assetMapper;

    @Autowired
    private AssetAssignmentMapper assetAssignmentMapper;

    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;

    /** 貸与・割当先は実在確認される（#293）ため、実在する要員を作ってIDを返す。 */
    private Long createEngineerId(String name) {
        Engineer engineer = Engineer.builder()
                .tenantId("default").legalEntityId(1L)
                .fullName(name + "-" + System.nanoTime())
                .employmentType("正社員").status("稼動中").build();
        engineerMapper.insert(engineer);
        return engineer.getId();
    }

    @Test
    @DisplayName("Asset Lifecycle: create -> assign -> return -> dispose")
    void testAssetFullLifecycle() {
        // 1. 資産作成
        Asset asset = Asset.builder()
                .assetTag("AST-FLOW-001")
                .assetName("Dell Latitude 5530")
                .category("PC")
                .status("IN_STOCK")
                .purchasePrice(new BigDecimal("120000.00"))
                .build();
        assetService.createAsset(asset, 1L);
        assertThat(asset.getId()).isNotNull();

        // イベントが記録されていること
        List<AssetEvent> events1 = assetEventService.getEventsByAssetId(asset.getId());
        assertThat(events1).hasSize(1);
        assertThat(events1.get(0).getEventType()).isEqualTo("CREATED");

        // 2. 貸与
        AssetAssignment assignment = assetAssignmentService.createAssignment(
                asset.getId(),
                "ENGINEER",
                createEngineerId("貸与先要員"),
                LocalDate.of(2026, 4, 1),
                LocalDate.of(2026, 9, 30),
                null,
                "新入社員貸与",
                1L
        );
        assertThat(assignment.getId()).isNotNull();

        Asset assignedAsset = assetService.getById(asset.getId());
        assertThat(assignedAsset.getStatus()).isEqualTo("ASSIGNED");

        // 貸与中の再貸与は拒否されること
        assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                asset.getId(),
                "ENGINEER",
                createEngineerId("二重貸与先要員"),
                LocalDate.of(2026, 5, 1),
                LocalDate.of(2026, 8, 31),
                null,
                "二重貸与試行",
                1L
        )).isInstanceOf(BusinessException.class);

        // 3. 返却
        AssetAssignment returned = assetAssignmentService.returnAssignment(
                assignment.getId(),
                LocalDate.now(),
                null,
                "退職に伴う返却",
                1L
        );
        assertThat(returned.getStatus()).isEqualTo("RETURNED");

        Asset inStockAsset = assetService.getById(asset.getId());
        assertThat(inStockAsset.getStatus()).isEqualTo("IN_STOCK");

        // 4. 廃棄
        Asset disposed = assetService.disposeAsset(asset.getId(), "リース満了廃棄", 1L, null);
        assertThat(disposed.getStatus()).isEqualTo("DISPOSED");

        Asset reserved = Asset.builder()
                .assetTag("AST-RESERVED-001")
                .assetName("Reserved device")
                .category("PC")
                .build();
        assetService.createAsset(reserved, 1L);
        assertThat(assetService.changeStatus(reserved.getId(), "reserved", "予約", 1L, null).getStatus())
                .isEqualTo("RESERVED");
        assertThatThrownBy(() -> assetService.changeStatus(reserved.getId(), "NOT_A_REAL_STATUS", "不正", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.asset.statusInvalid"));

        // 廃棄後の再貸与は拒否されること
        assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                asset.getId(),
                "ENGINEER",
                createEngineerId("廃棄後貸与先要員"),
                LocalDate.now(),
                null,
                null,
                "廃棄資産貸与試行",
                1L
        )).isInstanceOf(BusinessException.class);

        // 全イベント履歴の確認
        List<AssetEvent> allEvents = assetEventService.getEventsByAssetId(asset.getId());
        assertThat(allEvents).hasSize(4); // CREATED, ASSIGNED, RETURNED, DISPOSED
    }

    @Test
    @DisplayName("#293: 存在しない貸与先・他tenantの貸与先・不正な区分への貸与は拒否され資産は保管中のまま")
    void testAssignmentRejectsNonexistentAssignee() {
        Asset asset = Asset.builder()
                .assetTag("AST-ASSIGNEE-CHECK-" + System.nanoTime())
                .assetName("貸与先検証端末").category("PC").build();
        assetService.createAsset(asset, 1L);

        assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                asset.getId(), "ENGINEER", 999999L, LocalDate.now(), null, null, "存在しない要員", 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.assigneeNotFound");
        assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                asset.getId(), "USER", 999999L, LocalDate.now(), null, null, "存在しないユーザー", 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.assigneeNotFound");
        assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                asset.getId(), "DEPARTMENT", 1L, LocalDate.now(), null, null, "不正な区分", 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.assigneeTypeInvalid");

        // 他tenantの要員は、tenant文脈がある経路では見つからないものとして拒否する。
        Engineer otherTenant = Engineer.builder()
                .tenantId("other-tenant").legalEntityId(1L)
                .fullName("他tenant要員-" + System.nanoTime())
                .employmentType("正社員").status("稼動中").build();
        engineerMapper.insert(otherTenant);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            assertThatThrownBy(() -> assetAssignmentService.createAssignment(
                    asset.getId(), "ENGINEER", otherTenant.getId(), LocalDate.now(), null, null, "他tenant", 1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getMessageKey())
                    .isEqualTo("error.asset.assigneeNotFound");
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }

        assertThat(assetService.getById(asset.getId()).getStatus()).isEqualTo("IN_STOCK");
        assertThat(assetAssignmentService.getAssignmentHistoryByAssetId(asset.getId())).isEmpty();
    }

    @Test
    @DisplayName("#294: 負の取得価格・取得日より前のリース/保証満了日は項目別400で拒否される")
    void testAssetValidationRejectsNegativePriceAndInvertedDates() {
        String suffix = Long.toString(System.nanoTime());
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-VAL-NEG-" + suffix).assetName("検証端末").category("PC")
                .purchaseDate(LocalDate.of(2026, 12, 1)).purchasePrice(new BigDecimal("-5000"))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.purchasePriceNegative");
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-VAL-LEASE-" + suffix).assetName("検証端末").category("PC")
                .purchaseDate(LocalDate.of(2026, 12, 1)).leaseExpiry(LocalDate.of(2026, 1, 1))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.leaseExpiryBeforePurchaseDate");
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-VAL-WARR-" + suffix).assetName("検証端末").category("PC")
                .purchaseDate(LocalDate.of(2026, 12, 1)).warrantyExpiry(LocalDate.of(2026, 1, 1))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.warrantyExpiryBeforePurchaseDate");

        // 境界値（価格0・満了日=取得日）は登録できる。
        Asset ok = Asset.builder()
                .assetTag("AST-VAL-OK-" + suffix).assetName("検証端末").category("PC")
                .purchaseDate(LocalDate.of(2026, 12, 1)).purchasePrice(BigDecimal.ZERO)
                .leaseExpiry(LocalDate.of(2026, 12, 1)).build();
        assetService.createAsset(ok, 1L);
        assertThat(ok.getId()).isNotNull();

        // 編集でも負の価格へは変更できず、元の値が残る。
        Asset edit = new Asset();
        edit.setId(ok.getId());
        edit.setVersion(0);
        edit.setPurchasePrice(new BigDecimal("-1"));
        assertThatThrownBy(() -> assetService.updateAsset(edit, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.purchasePriceNegative");
        assertThat(assetService.getById(ok.getId()).getPurchasePrice()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("取得価格がDECIMAL(12,2)の桁を超えたら500でなく項目別400で拒否される")
    void testPurchasePriceDigitsValidation() {
        String suffix = Long.toString(System.nanoTime());
        // 整数部11桁・小数部3桁は登録できない（DB桁あふれ／黙った丸め防止）。
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-DIG-INT-" + suffix).assetName("検証端末").category("PC")
                .purchasePrice(new BigDecimal("10000000000"))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.purchasePriceDigits");
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-DIG-FRAC-" + suffix).assetName("検証端末").category("PC")
                .purchasePrice(new BigDecimal("100.001"))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.purchasePriceDigits");

        // 境界値（整数部10桁・小数部2桁の最大値）は登録できる。
        Asset ok = Asset.builder()
                .assetTag("AST-DIG-OK-" + suffix).assetName("検証端末").category("PC")
                .purchasePrice(new BigDecimal("9999999999.99"))
                .build();
        assetService.createAsset(ok, 1L);
        assertThat(ok.getId()).isNotNull();

        // 編集でも桁超過へは変更できず、元の値が残る。
        Asset edit = new Asset();
        edit.setId(ok.getId());
        edit.setVersion(0);
        edit.setPurchasePrice(new BigDecimal("99999999999.99"));
        assertThatThrownBy(() -> assetService.updateAsset(edit, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.purchasePriceDigits");
        assertThat(assetService.getById(ok.getId()).getPurchasePrice())
                .isEqualByComparingTo(new BigDecimal("9999999999.99"));
    }

    @Test
    @DisplayName("資産区分の許可外・32文字超過と実在しない所有法人は項目別400で拒否される")
    void testCategoryAndOwnerCompanyValidation() {
        String suffix = Long.toString(System.nanoTime());
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-CAT-NG-" + suffix).assetName("検証端末").category("LAPTOP")
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.categoryInvalid");
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-CAT-LONG-" + suffix).assetName("検証端末")
                .category("X".repeat(33))
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.categoryTooLong");
        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-OWNER-NG-" + suffix).assetName("検証端末").category("PC")
                .ownerCompanyId(987654321L)
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.ownerCompanyNotFound");

        // 編集でも許可外区分・実在しない所有法人へは変更できず、元の値が残る。
        Asset ok = Asset.builder()
                .assetTag("AST-CAT-OK-" + suffix).assetName("検証端末").category("TABLET")
                .build();
        assetService.createAsset(ok, 1L);
        Asset editCategory = new Asset();
        editCategory.setId(ok.getId());
        editCategory.setVersion(0);
        editCategory.setCategory("PRINTER");
        assertThatThrownBy(() -> assetService.updateAsset(editCategory, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.categoryInvalid");
        Asset editOwner = new Asset();
        editOwner.setId(ok.getId());
        editOwner.setVersion(0);
        editOwner.setOwnerCompanyId(987654321L);
        assertThatThrownBy(() -> assetService.updateAsset(editOwner, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.asset.validation.ownerCompanyNotFound");
        Asset reloaded = assetService.getById(ok.getId());
        assertThat(reloaded.getCategory()).isEqualTo("TABLET");
        assertThat(reloaded.getOwnerCompanyId()).isNull();
    }

    @Test
    @DisplayName("#295: 編集で空にした任意項目はNULL保存され、未送信項目は既存値が保持される")
    void testUpdateClearsExplicitlyEmptiedFieldsOnly() {
        Asset asset = Asset.builder()
                .assetTag("AST-CLEAR-" + System.nanoTime())
                .assetName("クリア検証端末").category("PC")
                .serialNo("SN-001").location("東京本社 倉庫A")
                .purchaseDate(LocalDate.of(2026, 4, 1))
                .purchasePrice(new BigDecimal("150000"))
                .warrantyExpiry(LocalDate.of(2029, 3, 31))
                .leaseExpiry(LocalDate.of(2029, 3, 31))
                .note("備考あり")
                .build();
        assetService.createAsset(asset, 1L);

        // 画面の編集保存と同じ形: 取得価格・リース満了日を空（null）、保管場所を変更。
        // シリアルNo等は送らない（未送信）ので既存値が残ること。
        Asset edit = new Asset();
        edit.setId(asset.getId());
        edit.setVersion(0);
        edit.setLocation("QA1-倉庫");
        edit.setPurchasePrice(null);
        edit.setLeaseExpiry(null);
        edit.setNote("");
        assetService.updateAsset(edit, 1L);

        Asset updated = assetService.getById(asset.getId());
        assertThat(updated.getPurchasePrice()).isNull();
        assertThat(updated.getLeaseExpiry()).isNull();
        assertThat(updated.getNote()).isNull();
        assertThat(updated.getLocation()).isEqualTo("QA1-倉庫");
        assertThat(updated.getSerialNo()).isEqualTo("SN-001");
        assertThat(updated.getPurchaseDate()).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(updated.getWarrantyExpiry()).isEqualTo(LocalDate.of(2029, 3, 31));
    }

    @Test
    @DisplayName("#297: 貸与履歴・イベント・棚卸し明細に表示名（氏名/資産タグ・名称）が詰まる")
    void testDisplayNamesAreResolvedForHistoryEventsAndInventory() {
        String suffix = Long.toString(System.nanoTime());
        Engineer engineer = Engineer.builder()
                .tenantId("default").legalEntityId(1L)
                .fullName("表示名検証要員-" + suffix)
                .employmentType("正社員").status("稼動中").build();
        engineerMapper.insert(engineer);

        Asset asset = Asset.builder()
                .assetTag("AST-DISPLAY-" + suffix)
                .assetName("表示名検証端末").category("PC").build();
        assetService.createAsset(asset, 1L);
        assetAssignmentService.createAssignment(asset.getId(), "ENGINEER", engineer.getId(),
                LocalDate.now(), LocalDate.now().plusMonths(1), null, "表示名検証", 1L);

        List<AssetAssignment> history = assetAssignmentService.getAssignmentHistoryByAssetId(asset.getId());
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getAssigneeName()).isEqualTo(engineer.getFullName());

        List<AssetEvent> events = assetEventService.getEventsByAssetId(asset.getId());
        AssetEvent assigned = events.stream()
                .filter(e -> "ASSIGNED".equals(e.getEventType())).findFirst().orElseThrow();
        assertThat(assigned.getAssigneeName()).isEqualTo(engineer.getFullName());
        assertThat(assigned.getEventSummary()).contains(engineer.getFullName())
                .doesNotContain("ENGINEER#");

        AssetInventoryRun run = assetInventoryService.startInventoryRun(
                "INV-DISPLAY-" + suffix, "表示名検証棚卸し", LocalDate.now(), 1L);
        AssetInventoryItem item = assetInventoryService.getItemsByRunId(run.getId()).stream()
                .filter(i -> asset.getId().equals(i.getAssetId())).findFirst().orElseThrow();
        assertThat(item.getAssetTag()).isEqualTo(asset.getAssetTag());
        assertThat(item.getAssetName()).isEqualTo("表示名検証端末");

        // 他tenant文脈では氏名を出さない。
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("other-tenant");
        try {
            assertThat(assetAssignmentService.getAssignmentHistoryByAssetId(asset.getId())
                    .get(0).getAssigneeName()).isNull();
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }
    }

    @Test
    @EnableDefaultTenantTestContext
    @DisplayName("Asset status transitions reject forbidden resurrection and assignment shortcuts")
    void testAssetStatusTransitionGuard() {
        Asset inStock = Asset.builder()
                .assetTag("AST-TRANSITION-IN-STOCK-" + System.nanoTime())
                .assetName("Transition in stock")
                .category("PC")
                .build();
        assetService.createAsset(inStock, 1L);
        assertThatThrownBy(() -> assetService.changeStatus(
                inStock.getId(), "ASSIGNED", "貸与行なしの直接変更", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.asset.dedicatedTransitionRequired"));
        assertThatThrownBy(() -> assetService.changeStatus(
                inStock.getId(), "LOST", "紛失専用処理の迂回", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.asset.dedicatedTransitionRequired"));
        assertThatThrownBy(() -> assetService.changeStatus(
                inStock.getId(), "DISPOSED", "廃棄専用処理の迂回", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.asset.dedicatedTransitionRequired"));
        assertThat(assetService.getById(inStock.getId()).getStatus()).isEqualTo("IN_STOCK");

        assertThatThrownBy(() -> assetService.createAsset(Asset.builder()
                .assetTag("AST-TRANSITION-DIRECT-LOST-" + System.nanoTime())
                .assetName("Direct lost registration")
                .category("PC")
                .status("LOST")
                .build(), 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.asset.createStatusInvalid"));

        Asset disposed = Asset.builder()
                .assetTag("AST-TRANSITION-DISPOSED-" + System.nanoTime())
                .assetName("Transition disposed")
                .category("PC")
                .build();
        assetService.createAsset(disposed, 1L);
        assetService.disposeAsset(disposed.getId(), "廃棄", 1L, null);
        assertThatThrownBy(() -> assetService.changeStatus(
                disposed.getId(), "RESERVED", "廃棄済み資産の復活", 1L, null))
                .isInstanceOf(BusinessException.class);
        assertThat(assetService.getById(disposed.getId()).getStatus()).isEqualTo("DISPOSED");

        Asset lost = Asset.builder()
                .assetTag("AST-TRANSITION-LOST-" + System.nanoTime())
                .assetName("Transition lost")
                .category("PC")
                .build();
        assetService.createAsset(lost, 1L);
        assetService.reportLost(lost.getId(), "紛失", 1L, null);
        assertThatThrownBy(() -> assetService.changeStatus(
                lost.getId(), "UNDER_MAINTENANCE", "紛失資産の修理戻し", 1L, null))
                .isInstanceOf(BusinessException.class);

        Asset maintenance = Asset.builder()
                .assetTag("AST-TRANSITION-MAINT-" + System.nanoTime())
                .assetName("Transition maintenance")
                .category("PC")
                .build();
        assetService.createAsset(maintenance, 1L);
        assetService.changeStatus(maintenance.getId(), "UNDER_MAINTENANCE", "保守開始", 1L, null);
        assertThatThrownBy(() -> assetService.changeStatus(
                maintenance.getId(), "ASSIGNED", "保守中の直接貸与", 1L, null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> assetService.disposeAsset(
                maintenance.getId(), "保守中の廃棄", 1L, null))
                .isInstanceOf(BusinessException.class);
        assertThat(assetService.restoreToStock(maintenance.getId(), "保守完了", 1L, null).getStatus())
                .isEqualTo("IN_STOCK");
    }

    @Test
    @DisplayName("Asset Inventory Run: start -> item check -> complete with reconciliation counts")
    void testInventoryRunFlow() {
        // テスト用資産を作成
        Asset a1 = Asset.builder().assetTag("AST-INV-001").assetName("Display A").category("MONITOR").status("IN_STOCK").location("東京本社").build();
        Asset a2 = Asset.builder().assetTag("AST-INV-002").assetName("Display B").category("MONITOR").status("IN_STOCK").location("大阪支社").build();
        assetService.createAsset(a1, 1L);
        assetService.createAsset(a2, 1L);

        // 棚卸し開始
        AssetInventoryRun run = assetInventoryService.startInventoryRun("INV-TEST-2026", "2026上期棚卸し", LocalDate.now(), 1L);
        assertThat(run.getId()).isNotNull();
        assertThat(run.getTotalAssets()).isGreaterThanOrEqualTo(2);

        List<AssetInventoryItem> items = assetInventoryService.getItemsByRunId(run.getId());
        assertThat(items).isNotEmpty();

        // 1件目を MATCH、2件目を DISCREPANCY で記録
        AssetInventoryItem item1 = items.get(0);
        assetInventoryService.recordItemCheck(item1.getId(), "IN_STOCK", "東京本社", "MATCH", "確認完了", null, 1L);

        if (items.size() > 1) {
            AssetInventoryItem item2 = items.get(1);
            assetInventoryService.recordItemCheck(item2.getId(), "IN_STOCK", "名古屋営業所", "DISCREPANCY", "場所異動未届出", "台帳場所更新", 1L);
        }

        // 未確認が残ると完了できない（#1159）ため、残りも確認する。
        for (int i = 2; i < items.size(); i++) {
            assetInventoryService.recordItemCheck(items.get(i).getId(), "IN_STOCK", "東京本社", "MATCH", "確認完了", null, 1L);
        }

        // 棚卸し完了
        AssetInventoryRun completed = assetInventoryService.completeInventoryRun(run.getId(), 1L);
        assertThat(completed.getStatus()).isEqualTo("COMPLETED");
        assertThat(completed.getCompletedAt()).isNotNull();
        assertThat(completed.getMatchedCount()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("Inventory observed status accepts and normalizes all six asset states")
    void testInventoryObservedStatusVocabulary() {
        Asset asset = Asset.builder()
                .assetTag("AST-INV-STATUS-" + System.nanoTime())
                .assetName("Inventory status device")
                .category("PC")
                .build();
        assetService.createAsset(asset, 1L);

        AssetInventoryRun run = assetInventoryService.startInventoryRun(
                "INV-STATUS-" + System.nanoTime(), "状態語彙確認", LocalDate.now(), 1L);
        AssetInventoryItem item = assetInventoryService.getItemsByRunId(run.getId()).stream()
                .filter(candidate -> asset.getId().equals(candidate.getAssetId()))
                .findFirst()
                .orElseThrow();

        for (String status : List.of(
                "IN_STOCK", "ASSIGNED", "UNDER_MAINTENANCE", "LOST", "DISPOSED", "RESERVED")) {
            String input = "RESERVED".equals(status) ? " reserved " : status;
            AssetInventoryItem checked = assetInventoryService.recordItemCheck(
                    item.getId(), input, "棚卸し場所", "MATCH", null, null, 1L);
            assertThat(checked.getObservedStatus()).isEqualTo(status);
        }
        assertThatThrownBy(() -> assetInventoryService.recordItemCheck(
                item.getId(), "NOT_A_REAL_STATUS", "棚卸し場所", "MATCH", null, null, 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("実地確認ステータスが不正です");
    }

    @Test
    @DisplayName("License Plan & Assignment: assign, limit exceeded, release")
    void testLicensePlanAndAssignment() {
        LicensePlan plan = LicensePlan.builder()
                .planCode("LIC-SLACK-TEST")
                .planName("Slack Enterprise")
                .seatLimit(1)
                .allocatedCount(0)
                .costPerSeat(new BigDecimal("1500.00"))
                .status("ACTIVE")
                .build();
        licenseService.savePlan(plan, 1L);

        // 1席目割当 (成功)
        Long licenseEngineer1 = createEngineerId("ライセンス要員1");
        Long licenseEngineer2 = createEngineerId("ライセンス要員2");
        LicenseAssignment a1 = licenseService.assignLicense(plan.getId(), "ENGINEER", licenseEngineer1, null, LocalDate.now(), 1L);
        assertThat(a1.getId()).isNotNull();

        // 2席目割当 (上限1席のため拒否)
        assertThatThrownBy(() -> licenseService.assignLicense(plan.getId(), "ENGINEER", licenseEngineer2, null, LocalDate.now(), 1L))
                .isInstanceOf(BusinessException.class);

        // 1席目解放 (成功)
        LicenseAssignment released = licenseService.releaseLicense(a1.getId(), LocalDate.now(), 1L);
        assertThat(released.getStatus()).isEqualTo("RELEASED");

        // 解放後に再度割当可能であること
        LicenseAssignment a2 = licenseService.assignLicense(plan.getId(), "ENGINEER", licenseEngineer2, null, LocalDate.now(), 1L);
        assertThat(a2.getId()).isNotNull();
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @EnableDefaultTenantTestContext
    @DisplayName("External Account Reference: register, search, confirm revoke")
    void testExternalAccountReferenceFlow() {
        Engineer accountOwner = Engineer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .fullName("外部アカウントService要員-" + System.nanoTime())
                .employmentType("正社員")
                .status("Bench")
                .build();
        engineerMapper.insert(accountOwner);
        ExternalAccountSystem system = ExternalAccountSystem.builder()
                .systemCode("GOOGLE_TEST")
                .systemName("Google Workspace")
                .systemType("SAAS_MAIL")
                .isActive(1)
                .build();
        externalAccountService.saveSystem(system);

        ExternalAccountReference ref = externalAccountService.registerAccountReference(
                system.getId(),
                "test.engineer@ses-test.jp",
                "ENGINEER",
                accountOwner.getId(),
                "MEMBER",
                1L
        );
        assertThat(ref.getId()).isNotNull();
        assertThat(ref.getStatus()).isEqualTo("ACTIVE");

        // 検索
        IPage<ExternalAccountReference> page = externalAccountService.searchAccounts(
                1, 10, system.getId(), "ENGINEER", accountOwner.getId(), "ACTIVE");
        assertThat(page.getRecords()).hasSize(1);

        // 失効完了確認
        ExternalAccountReference revoked = externalAccountService.confirmRevoke(ref.getId(), 1L);
        assertThat(revoked.getStatus()).isEqualTo("REVOKED");
        assertThat(revoked.getRevokeConfirmedAt()).isNotNull();
        assertThat(revoked.getRevokeConfirmedBy()).isEqualTo(1L);
        assertThat(revoked.getRevokeConfirmedSource()).isEqualTo("MANUAL_API");
    }

    @Test
    @EnableDefaultTenantTestContext
    @DisplayName("紛失インシデント: 専用報告で全対応項目を保持し緊急通知を一重化する")
    void testLostIncidentLedgerAndEmergencyAlert() {
        Asset asset = Asset.builder()
                .assetTag("AST-LOST-INCIDENT-" + System.nanoTime())
                .assetName("Lost incident device")
                .category("PC")
                .build();
        assetService.createAsset(asset, 1L);

        Document evidence = new Document();
        evidence.setTenantId("default");
        evidence.setLegalEntityId("1");
        evidence.setDocumentType("INTERNAL");
        evidence.setTitle("紛失届証跡");
        evidence.setDirection("INTERNAL");
        evidence.setStatus("DRAFT");
        evidence.setCurrency("JPY");
        evidence.setLegalHoldFlag(0);
        evidence.setVersion(1L);
        documentMapper.insert(evidence);

        assetService.reportLost(asset.getId(), "出張先で紛失", 1L, evidence.getId());
        AssetLostIncident initial = assetLostIncidentService.getByAssetId(asset.getId());
        assertThat(initial.getReportedAt()).isNotNull();
        assertThat(initial.getReportedBy()).isEqualTo(1L);
        assertThat(initial.getRemoteWipeStatus()).isEqualTo("NOT_REQUESTED");
        assertThat(initial.getInsuranceClaimStatus()).isEqualTo("NOT_APPLIED");
        assertThat(initial.getRelatedDocumentIds()).containsExactly(evidence.getId());
        assertThat(documentLinkMapper.findDocumentIdsByTarget("ASSET_LOST_INCIDENT", initial.getId()))
                .containsExactly(evidence.getId());
        List<Notification> notificationsBeforeResend = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, "ASSET_LOST_INCIDENT")
                .like(Notification::getDedupeKey, "asset:lost:" + initial.getId()));
        assertThat(notificationsBeforeResend).isNotEmpty();
        assertThat(assetEventMapper.selectByAssetId(asset.getId()).stream()
                .filter(event -> "REPORTED_LOST".equals(event.getEventType())))
                .hasSize(1);

        LocalDateTime requestedAt = LocalDateTime.now().minusHours(3);
        LocalDateTime executedAt = LocalDateTime.now().minusHours(2);
        LocalDateTime confirmedAt = LocalDateTime.now().minusHours(1);
        AssetLostIncident updated = assetLostIncidentService.update(
                asset.getId(), "MDMで端末を隔離", "CONFIRMED", requestedAt, executedAt, confirmedAt,
                "POLICE-2026-0001", "APPLIED", LocalDateTime.now().minusMinutes(30),
                List.of(evidence.getId()), 1L, initial.getVersion());
        assertThat(updated.getRemoteWipeStatus()).isEqualTo("CONFIRMED");
        assertThat(updated.getRemoteWipeRequestedAt()).isEqualTo(requestedAt);
        assertThat(updated.getRemoteWipeExecutedAt()).isEqualTo(executedAt);
        assertThat(updated.getRemoteWipeConfirmedAt()).isEqualTo(confirmedAt);
        assertThat(updated.getPoliceReportNumber()).isEqualTo("POLICE-2026-0001");
        assertThat(updated.getInsuranceClaimStatus()).isEqualTo("APPLIED");
        assertThat(updated.getInsuranceClaimedAt()).isNotNull();
        assertThat(assetLostIncidentMapper.selectLatestByAssetId(asset.getId()).getId())
                .isEqualTo(initial.getId());

        // #988: 画面からの全項目の更新は空の日時・届出番号を消し、関連文書は送らなければ変えない。
        com.ses.dto.asset.AssetLostIncidentUpdateRequest form = new com.ses.dto.asset.AssetLostIncidentUpdateRequest();
        form.setReplaceAll(true);
        form.setVersion(updated.getVersion());
        form.setIncidentDetails("駅で紛失");
        form.setRemoteWipeStatus("EXECUTED");
        form.setRemoteWipeExecutedAt(executedAt);
        form.setPoliceReportNumber("");
        form.setInsuranceClaimStatus("NOT_APPLIED");
        assetLostIncidentService.replace(asset.getId(), form, 1L);
        AssetLostIncident replaced = assetLostIncidentService.getByAssetId(asset.getId());
        assertThat(replaced.getIncidentDetails()).isEqualTo("駅で紛失");
        assertThat(replaced.getRemoteWipeRequestedAt()).isNull();
        assertThat(replaced.getRemoteWipeExecutedAt()).isNotNull();
        assertThat(replaced.getRemoteWipeConfirmedAt()).isNull();
        assertThat(replaced.getPoliceReportNumber()).isNull();
        assertThat(replaced.getInsuranceClaimedAt()).isNull();
        assertThat(replaced.getRelatedDocumentIds()).containsExactly(evidence.getId());
        assertThat(assetEventMapper.selectByAssetId(asset.getId()).stream()
                .filter(event -> "LOST_INCIDENT_UPDATED".equals(event.getEventType()))).hasSize(2);

        // 同じLOST報告を再送してもインシデント・緊急通知を増殖させない。
        assetService.reportLost(asset.getId(), "再送", 1L, evidence.getId());
        assertThat(assetLostIncidentMapper.selectCount(new LambdaQueryWrapper<AssetLostIncident>()
                .eq(AssetLostIncident::getAssetId, asset.getId()))).isEqualTo(1);
        List<Notification> notificationsAfterResend = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, "ASSET_LOST_INCIDENT")
                .like(Notification::getDedupeKey, "asset:lost:" + initial.getId()));
        assertThat(notificationsAfterResend)
                .hasSize(notificationsBeforeResend.size())
                .extracting(Notification::getDedupeKey)
                .containsExactlyInAnyOrderElementsOf(
                        notificationsBeforeResend.stream().map(Notification::getDedupeKey).toList());
    }
    @Test
    @EnableDefaultTenantTestContext
    @DisplayName("#789: 紛失資産の返却・発見復帰・免除後の廃棄で貸与が終端状態になり現在貸与に残らない")
    void testLostAssetReturnRestoreDisposeWaive() {
        // 1. 紛失後に発見して返却できる
        Long engineerId = createEngineerId("紛失返却要員");
        Asset asset = Asset.builder().assetTag("AST-LOST-RET-" + System.nanoTime())
                .assetName("Lost Return PC").category("PC").build();
        assetService.createAsset(asset, 1L);
        AssetAssignment assignment = assetAssignmentService.createAssignment(
                asset.getId(), "ENGINEER", engineerId, LocalDate.now(), null, null, "貸与", 1L);
        assetService.reportLost(asset.getId(), "紛失", 1L, null);
        assertThat(assetService.getById(asset.getId()).getStatus()).isEqualTo("LOST");
        AssetAssignment returned = assetAssignmentService.returnAssignment(
                assignment.getId(), LocalDate.now(), null, "発見して返却", 1L);
        assertThat(returned.getStatus()).isEqualTo("RETURNED");
        assertThat(assetService.getById(asset.getId()).getStatus()).isEqualTo("IN_STOCK");
        assertThat(assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId)).isEmpty();

        // 2. 紛失後に発見・復帰すると貸与中へ戻り、通常返却できる
        Asset asset2 = Asset.builder().assetTag("AST-LOST-FOUND-" + System.nanoTime())
                .assetName("Lost Found PC").category("PC").build();
        assetService.createAsset(asset2, 1L);
        AssetAssignment assignment2 = assetAssignmentService.createAssignment(
                asset2.getId(), "ENGINEER", engineerId, LocalDate.now(), null, null, "貸与", 1L);
        assetService.reportLost(asset2.getId(), "紛失", 1L, null);
        assertThat(assetService.restoreToStock(asset2.getId(), "発見", 1L, null).getStatus())
                .isEqualTo("ASSIGNED");
        assetAssignmentService.returnAssignment(assignment2.getId(), LocalDate.now(), null, "返却", 1L);
        assertThat(assetService.getById(asset2.getId()).getStatus()).isEqualTo("IN_STOCK");

        // 3. 未返却貸与が残る紛失資産は廃棄だけでは貸与を免除できない（承認済み例外申請が必須）。
        //    免除後に廃棄でき、現在貸与・退社ゲート対象に残らない
        Asset asset3 = Asset.builder().assetTag("AST-LOST-DISP-" + System.nanoTime())
                .assetName("Lost Dispose PC").category("PC").build();
        assetService.createAsset(asset3, 1L);
        AssetAssignment assignment3 = assetAssignmentService.createAssignment(
                asset3.getId(), "ENGINEER", engineerId, LocalDate.now(), null, null, "貸与", 1L);
        assetService.reportLost(asset3.getId(), "紛失", 1L, null);
        assertThatThrownBy(() -> assetService.disposeAsset(asset3.getId(), "紛失廃棄", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.asset.disposeWithUnreturnedAssignment"));
        assertThat(assetService.getById(asset3.getId()).getStatus()).isEqualTo("LOST");
        assertThat(assetAssignmentMapper.selectById(assignment3.getId()).getStatus()).isEqualTo("ACTIVE");
        ApprovalRequest approval3 = ApprovalRequest.builder()
                .requestNo("AR-LOST-DISP-" + (System.nanoTime() % 1_000_000_000L))
                .requestType("LIFECYCLE_EXCEPTION").targetType("ASSET_ASSIGNMENT")
                .targetId(assignment3.getId()).applicantId(1L)
                .payloadJson("{}").routeSnapshotJson("[]").status("APPROVED").version(1).build();
        approvalRequestMapper.insert(approval3);
        assetAssignmentService.waiveAssignment(assignment3.getId(), "紛失免除", approval3.getId(), 1L);
        assetService.disposeAsset(asset3.getId(), "紛失廃棄", 1L, null);
        AssetAssignment closed = assetAssignmentMapper.selectById(assignment3.getId());
        assertThat(closed.getStatus()).isEqualTo("WAIVED");
        assertThat(closed.getActualReturnDate()).isNotNull();
        assertThat(assetService.getById(asset3.getId()).getStatus()).isEqualTo("DISPOSED");
        assertThat(assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId)).isEmpty();

        // 4. 旧データ救済: 既にDISPOSEDなのにACTIVE貸与が残る場合も廃棄再実行では閉じず、
        //    承認済み例外申請の免除で閉じる（その後の廃棄再実行は素通り）
        Asset asset4 = Asset.builder().assetTag("AST-LOST-LEGACY-" + System.nanoTime())
                .assetName("Lost Legacy PC").category("PC").build();
        assetService.createAsset(asset4, 1L);
        AssetAssignment assignment4 = assetAssignmentService.createAssignment(
                asset4.getId(), "ENGINEER", engineerId, LocalDate.now(), null, null, "貸与", 1L);
        Asset legacy = assetMapper.selectById(asset4.getId());
        legacy.setStatus("DISPOSED");
        assetMapper.updateById(legacy);
        assertThatThrownBy(() -> assetService.disposeAsset(asset4.getId(), "旧データ整理", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.asset.disposeWithUnreturnedAssignment"));
        ApprovalRequest approval4 = ApprovalRequest.builder()
                .requestNo("AR-LOST-LEGACY-" + (System.nanoTime() % 1_000_000_000L))
                .requestType("LIFECYCLE_EXCEPTION").targetType("ASSET_ASSIGNMENT")
                .targetId(assignment4.getId()).applicantId(1L)
                .payloadJson("{}").routeSnapshotJson("[]").status("APPROVED").version(1).build();
        approvalRequestMapper.insert(approval4);
        assetAssignmentService.waiveAssignment(assignment4.getId(), "旧データ免除", approval4.getId(), 1L);
        assetService.disposeAsset(asset4.getId(), "旧データ整理", 1L, null);
        assertThat(assetAssignmentMapper.selectById(assignment4.getId()).getStatus()).isEqualTo("WAIVED");
        assertThat(assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId)).isEmpty();

        // 5. 紛失資産でも承認済み例外申請があれば免除でき、資産はLOSTのまま
        Asset asset5 = Asset.builder().assetTag("AST-LOST-WAIVE-" + System.nanoTime())
                .assetName("Lost Waive PC").category("PC").build();
        assetService.createAsset(asset5, 1L);
        AssetAssignment assignment5 = assetAssignmentService.createAssignment(
                asset5.getId(), "ENGINEER", engineerId, LocalDate.now(), null, null, "貸与", 1L);
        assetService.reportLost(asset5.getId(), "紛失", 1L, null);
        ApprovalRequest approval = ApprovalRequest.builder()
                .requestNo("AR-LOST-" + (System.nanoTime() % 1_000_000_000L))
                .requestType("LIFECYCLE_EXCEPTION").targetType("ASSET_ASSIGNMENT")
                .targetId(assignment5.getId()).applicantId(1L)
                .payloadJson("{}").routeSnapshotJson("[]").status("APPROVED").version(1).build();
        approvalRequestMapper.insert(approval);
        AssetAssignment waived = assetAssignmentService.waiveAssignment(
                assignment5.getId(), "紛失免除", approval.getId(), 1L);
        assertThat(waived.getStatus()).isEqualTo("WAIVED");
        assertThat(assetService.getById(asset5.getId()).getStatus()).isEqualTo("LOST");
        assertThat(assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId)).isEmpty();
    }

    @Test
    @DisplayName("#790: 資産系の業務エラーは汎用文言でなく項目別メッセージキーで返る")
    void testAssetBusinessErrorsUseMessageKeys() {
        String tag = "AST-ERRKEY-" + System.nanoTime();
        Asset asset = Asset.builder().assetTag(tag).assetName("ErrKey PC").category("PC").build();
        assetService.createAsset(asset, 1L);
        // 重複タグ
        assertThatThrownBy(() -> assetService.createAsset(
                Asset.builder().assetTag(tag).assetName("Dup PC").category("PC").build(), 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.asset.assetTagDuplicate"));
        Long engineerId = createEngineerId("エラーキー要員");
        assetAssignmentService.createAssignment(asset.getId(), "ENGINEER", engineerId,
                LocalDate.now(), null, null, "貸与", 1L);
        // 二重貸与
        assertThatThrownBy(() -> assetAssignmentService.createAssignment(asset.getId(), "ENGINEER",
                engineerId, LocalDate.now(), null, null, "二重", 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.asset.assignment.notLendable"));
        // 貸与中廃棄
        assertThatThrownBy(() -> assetService.disposeAsset(asset.getId(), "廃棄", 1L, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.asset.disposeWhileAssigned"));
    }

    @Test
    void 廃棄の理由が空か長すぎれば断る() {
        for (String reason : new String[]{null, " ", "あ".repeat(201)}) {
            org.junit.jupiter.api.Assertions.assertEquals(400, org.junit.jupiter.api.Assertions.assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> assetService.disposeAsset(1L, reason, 1L, null)).getCode());
        }
    }

    @Test
    @DisplayName("#1693 資産編集: 古い版・版なしは409/400で先の値と履歴が残る")
    void assetStaleVersionRejected() {
        Asset asset = Asset.builder()
                .assetTag("AST-1693-" + System.nanoTime()).assetName("同時編集端末").category("PC")
                .location("倉庫A").note("初期備考").build();
        assetService.createAsset(asset, 1L);
        Integer openedVersion = assetService.getById(asset.getId()).getVersion();

        Asset a = new Asset();
        a.setId(asset.getId());
        a.setVersion(openedVersion);
        a.setLocation("倉庫B");
        assetService.updateAsset(a, 1L);
        long updatedEvents = assetEventMapper.selectByAssetId(asset.getId()).stream()
                .filter(e -> "UPDATED".equals(e.getEventType())).count();

        Asset b = new Asset();
        b.setId(asset.getId());
        b.setVersion(openedVersion);
        b.setLocation("倉庫A");
        b.setNote("Bの備考");
        assertThatThrownBy(() -> assetService.updateAsset(b, 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.common.optimisticLock");
                });

        Asset noVersion = new Asset();
        noVersion.setId(asset.getId());
        noVersion.setNote("版なし");
        assertThatThrownBy(() -> assetService.updateAsset(noVersion, 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));

        Asset after = assetService.getById(asset.getId());
        assertThat(after.getLocation()).isEqualTo("倉庫B");
        assertThat(after.getNote()).isEqualTo("初期備考");
        assertThat(assetEventMapper.selectByAssetId(asset.getId()).stream()
                .filter(e -> "UPDATED".equals(e.getEventType())).count())
                .isEqualTo(updatedEvents);
    }

    @Test
    @EnableDefaultTenantTestContext
    @DisplayName("#1693 紛失対応: 古い版・版なしは409/400で受理番号が消えない")
    void lostIncidentStaleVersionRejected() {
        Asset asset = Asset.builder()
                .assetTag("AST-1693-LOST-" + System.nanoTime()).assetName("紛失端末").category("PC")
                .build();
        assetService.createAsset(asset, 1L);
        assetService.reportLost(asset.getId(), "出張先で紛失", 1L, null);
        AssetLostIncident opened = assetLostIncidentService.getByAssetId(asset.getId());

        com.ses.dto.asset.AssetLostIncidentUpdateRequest a =
                new com.ses.dto.asset.AssetLostIncidentUpdateRequest();
        a.setReplaceAll(true);
        a.setVersion(opened.getVersion());
        a.setIncidentDetails("出張先で紛失");
        a.setRemoteWipeStatus("REQUESTED");
        a.setPoliceReportNumber("POLICE-1693");
        a.setInsuranceClaimStatus("NOT_APPLIED");
        assetLostIncidentService.replace(asset.getId(), a, 1L);

        com.ses.dto.asset.AssetLostIncidentUpdateRequest b =
                new com.ses.dto.asset.AssetLostIncidentUpdateRequest();
        b.setReplaceAll(true);
        b.setVersion(opened.getVersion());
        b.setIncidentDetails("出張先で紛失");
        b.setRemoteWipeStatus("EXECUTED");
        b.setPoliceReportNumber("");
        b.setInsuranceClaimStatus("NOT_APPLIED");
        assertThatThrownBy(() -> assetLostIncidentService.replace(asset.getId(), b, 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));

        b.setVersion(null);
        assertThatThrownBy(() -> assetLostIncidentService.replace(asset.getId(), b, 1L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));

        AssetLostIncident after = assetLostIncidentService.getByAssetId(asset.getId());
        assertThat(after.getPoliceReportNumber()).isEqualTo("POLICE-1693");
        assertThat(after.getRemoteWipeStatus()).isEqualTo("REQUESTED");
    }

}
