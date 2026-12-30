package com.ses.service.gl.eltax;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetUpdateRequest;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetsView;
import com.ses.dto.gl.GlEltaxAssetDtos.ExportRequest;
import com.ses.dto.gl.GlEltaxAssetDtos.Group;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.service.gl.etax.EtaxText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 償却資産の種類別明細書: 提出先の分け方・増減・出した記録・scope（#1580）。会社・金額は全て架空。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Transactional
class GlEltaxAssetH2Test {

    private static final Long ENTITY = 9601L;
    private static final Long OTHER_ENTITY = 9602L;

    @Autowired private GlEltaxAssetService service;
    @Autowired private GlFixedAssetMapper assetMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setup() {
        loginAs("管理者", "default");
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, ?, ?, '事業部', '2020-01-01', '有効', 0)", ENTITY, "GL-" + ENTITY, "架空償却資産");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private GlFixedAsset insert(String code, String name, String treatment, String cost,
                                String group, String office) {
        GlFixedAsset a = new GlFixedAsset();
        a.setTenantId("default");
        a.setLegalEntityId(ENTITY);
        a.setAssetCode(code);
        a.setName(name);
        a.setAssetKind("TANGIBLE");
        a.setAssetCategory("TOOLS_EQUIPMENT");
        a.setAcquisitionDate(LocalDate.of(2026, 4, 1));
        a.setInServiceDate(LocalDate.of(2026, 4, 1));
        a.setAcquisitionCost(new BigDecimal(cost));
        a.setAccountId(1L);
        a.setExpenseAccountId(2L);
        a.setDepreciationTreatment(treatment);
        a.setDepreciationMethod("SME_IMMEDIATE".equals(treatment) ? "IMMEDIATE" : "STRAIGHT_LINE");
        a.setUsefulLifeYears(4);
        a.setResidualValue(BigDecimal.ONE);
        a.setPostingMode("INDIRECT");
        a.setStatus("ACTIVE");
        a.setEltSubmissionGroupCode(group);
        a.setEltSubmissionOfficeCode(office);
        a.setEltSubmissionName("架空提出先" + group);
        a.setEltQuantity(1);
        assetMapper.insert(a);
        return a;
    }

    private ExportRequest exportRequest(int year, String group, String office) {
        ExportRequest r = new ExportRequest();
        r.setLegalEntityId(ENTITY);
        r.setYear(year);
        r.setGroupCode(group);
        r.setOfficeCode(office);
        return r;
    }

    private static Group group(AssetsView view, String groupCode) {
        return view.groups().stream().filter(g -> groupCode.equals(g.groupCode())).findFirst().orElseThrow();
    }

    @Test
    void 二つの提出先に分かれて初年度は全増加で出した記録が残る() {
        insert("FA-001", "架空ノートPC", "SME_IMMEDIATE", "200000", "13101", "001");
        insert("FA-002", "架空サーバー", "NORMAL", "800000", "13102", "002");
        insert("FA-003", "架空一括資産", "LUMP_SUM_3Y", "150000", "13101", "001");

        AssetsView view = service.assets(ENTITY, 2027);
        assertThat(view.groups()).hasSize(2);
        assertThat(group(view, "13101").rows()).hasSize(1);
        assertThat(group(view, "13101").rows().get(0).changeType()).isEqualTo(1);
        assertThat(group(view, "13101").rows().get(0).reasonCode()).isEqualTo("FIRST_YEAR");
        assertThat(view.excludedAssets()).extracting(v -> v.assetCode()).containsExactly("FA-003");
        assertThat(view.excludedAssets().get(0).reasonCode()).isEqualTo("LUMP_SUM_3Y");

        var file = service.export(exportRequest(2027, "13101", "001"));
        String text = new String(file.content(), EtaxText.CSV_CHARSET);
        assertThat(text.split("\r\n")).hasSize(1);
        assertThat(text.split("\r\n")[0].split(",", -1)).hasSize(51);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_eltax_asset_export WHERE legal_entity_id = ? AND report_year = 2027",
                Integer.class, ENTITY)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_eltax_asset_export_line WHERE legal_entity_id = ?",
                Integer.class, ENTITY)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sha256 FROM t_eltax_asset_export WHERE legal_entity_id = ?",
                String.class, ENTITY)).hasSize(64);

        // 次の年に何も変わっていなければ増減0件（出した提出先だけ）
        service.export(exportRequest(2027, "13102", "002"));
        AssetsView next = service.assets(ENTITY, 2028);
        assertThat(next.groups()).hasSize(2);
        assertThat(next.groups()).allMatch(g -> g.rows().isEmpty());
        assertThat(group(next, "13101").previousYear()).isEqualTo(2027);
    }

    @Test
    void 処分は減少で提出先の移動は両方に出て内容変更は減少と増加になる() {
        GlFixedAsset disposed = insert("FA-101", "架空モニター", "NORMAL", "300000", "13101", "001");
        GlFixedAsset moved = insert("FA-102", "架空プリンター", "NORMAL", "400000", "13101", "001");
        GlFixedAsset changed = insert("FA-103", "架空デスク", "NORMAL", "500000", "13101", "001");
        service.export(exportRequest(2027, "13101", "001"));

        // 2027年12月31日に除却 → 2028年1月1日には持っていないので減少（事由2=減失）
        jdbcTemplate.update("UPDATE t_fixed_asset SET disposal_date = '2027-12-31', disposal_type = 'RETIREMENT', "
                + "status = 'RETIRED' WHERE id = ?", disposed.getId());
        // 提出先を移す
        AssetUpdateRequest move = new AssetUpdateRequest();
        move.setEltSubmissionGroupCode("13102");
        move.setEltSubmissionOfficeCode("002");
        move.setEltSubmissionName("架空提出先13102");
        move.setEltQuantity(1);
        service.updateAsset(moved.getId(), move);
        // 名称を変える → 減少+増加
        jdbcTemplate.update("UPDATE t_fixed_asset SET name = '架空デスク改' WHERE id = ?", changed.getId());

        AssetsView view = service.assets(ENTITY, 2028);
        Group from = group(view, "13101");
        assertThat(from.rows()).hasSize(4);
        assertThat(from.rows()).filteredOn(r -> "FA-101".equals(r.assetCode()))
                .singleElement().satisfies(r -> {
                    assertThat(r.changeType()).isEqualTo(2);
                    assertThat(r.changeReason()).isEqualTo(2);
                });
        assertThat(from.rows()).filteredOn(r -> "FA-102".equals(r.assetCode()))
                .singleElement().satisfies(r -> {
                    assertThat(r.changeType()).isEqualTo(2);
                    assertThat(r.changeReason()).isEqualTo(3);
                });
        // 内容変更の2行は、同じ資産コードで減少が増加より先に並ぶ
        assertThat(from.rows()).filteredOn(r -> "FA-103".equals(r.assetCode()))
                .extracting(r -> r.changeType()).containsExactly(2, 1);
        Group to = group(view, "13102");
        assertThat(to.rows()).singleElement().satisfies(r -> {
            assertThat(r.assetCode()).isEqualTo("FA-102");
            assertThat(r.changeType()).isEqualTo(1);
            assertThat(r.reasonCode()).isEqualTo("MOVED_IN");
        });

        // 両方出せば、さらに次の年は0件に戻る
        service.export(exportRequest(2028, "13101", "001"));
        service.export(exportRequest(2028, "13102", "002"));
        assertThat(service.assets(ENTITY, 2029).groups()).allMatch(g -> g.rows().isEmpty());

        // 逆向き（団体コードの大きい提出先から小さい提出先へ）に戻しても、保有の復元が壊れない
        AssetUpdateRequest back = new AssetUpdateRequest();
        back.setEltSubmissionGroupCode("13101");
        back.setEltSubmissionOfficeCode("001");
        back.setEltSubmissionName("架空提出先13101");
        back.setEltQuantity(1);
        service.updateAsset(moved.getId(), back);
        AssetsView backView = service.assets(ENTITY, 2029);
        assertThat(group(backView, "13102").rows()).singleElement()
                .satisfies(r -> assertThat(r.changeReason()).isEqualTo(3));
        assertThat(group(backView, "13101").rows()).singleElement()
                .satisfies(r -> assertThat(r.changeType()).isEqualTo(1));
        service.export(exportRequest(2029, "13101", "001"));
        service.export(exportRequest(2029, "13102", "002"));
        assertThat(service.assets(ENTITY, 2030).groups()).allMatch(g -> g.rows().isEmpty());
    }

    @Test
    void 提出先の移動で移った先だけ出しても翌年に移る前の減少が残る() {
        GlFixedAsset moved = insert("FA-601", "架空移動棚", "NORMAL", "300000", "13101", "001");
        service.export(exportRequest(2027, "13101", "001"));

        AssetUpdateRequest move = new AssetUpdateRequest();
        move.setEltSubmissionGroupCode("13102");
        move.setEltSubmissionOfficeCode("002");
        move.setEltSubmissionName("架空提出先13102");
        move.setEltQuantity(1);
        service.updateAsset(moved.getId(), move);

        // 移った先の増加だけを出す（移る前の減少はまだ出さない）
        AssetsView view = service.assets(ENTITY, 2028);
        assertThat(group(view, "13101").rows()).singleElement()
                .satisfies(r -> assertThat(r.changeReason()).isEqualTo(3));
        assertThat(group(view, "13102").rows()).singleElement()
                .satisfies(r -> assertThat(r.changeType()).isEqualTo(1));
        service.export(exportRequest(2028, "13102", "002"));

        // 翌年も移る前の減少が残り、移った先は0件
        AssetsView next = service.assets(ENTITY, 2029);
        assertThat(group(next, "13101").rows()).singleElement().satisfies(r -> {
            assertThat(r.assetCode()).isEqualTo("FA-601");
            assertThat(r.changeType()).isEqualTo(2);
            assertThat(r.changeReason()).isEqualTo(3);
            assertThat(r.reasonCode()).isEqualTo("MOVED_OUT");
        });
        assertThat(group(next, "13102").rows()).isEmpty();

        // 減少を出せば、さらに翌年は消える
        service.export(exportRequest(2029, "13101", "001"));
        assertThat(service.assets(ENTITY, 2030).groups())
                .allMatch(g -> g.rows().isEmpty());
    }

    @Test
    void 当年に出した後に除く移す処分しても元の提出先で0件の修正版を出せる() {
        GlFixedAsset excluded = insert("FA-701", "架空除く棚", "NORMAL", "300000", "13101", "001");
        GlFixedAsset moved = insert("FA-702", "架空移す棚", "NORMAL", "300000", "13102", "002");
        GlFixedAsset disposed = insert("FA-703", "架空処分棚", "NORMAL", "300000", "13103", "003");
        service.export(exportRequest(2027, "13101", "001"));
        service.export(exportRequest(2027, "13102", "002"));
        service.export(exportRequest(2027, "13103", "003"));

        // 出した後に「出さない」へ変える
        AssetUpdateRequest exclude = new AssetUpdateRequest();
        exclude.setEltSubmissionGroupCode("13101");
        exclude.setEltSubmissionOfficeCode("001");
        exclude.setEltSubmissionName("架空提出先13101");
        exclude.setEltReportFlag(0);
        exclude.setEltReportReason("架空の理由");
        exclude.setEltQuantity(1);
        service.updateAsset(excluded.getId(), exclude);
        // 出した後に別の提出先へ移す
        AssetUpdateRequest move = new AssetUpdateRequest();
        move.setEltSubmissionGroupCode("13104");
        move.setEltSubmissionOfficeCode("004");
        move.setEltSubmissionName("架空提出先13104");
        move.setEltQuantity(1);
        service.updateAsset(moved.getId(), move);
        // 出した後に1月1日より前の処分だったと直す
        jdbcTemplate.update("UPDATE t_fixed_asset SET disposal_date = '2026-12-31', "
                + "disposal_type = 'RETIREMENT', status = 'RETIRED' WHERE id = ?", disposed.getId());

        // 元の提出先はどれも組として残り、0件の修正版を出せる
        AssetsView view = service.assets(ENTITY, 2027);
        for (String code : List.of("13101", "13102", "13103")) {
            Group g = group(view, code);
            assertThat(g.rows()).isEmpty();
            assertThat(g.exportable()).isTrue();
            assertThat(g.lastExportId()).isNotNull();
        }
        assertThat(group(view, "13104").rows()).singleElement()
                .satisfies(r -> assertThat(r.changeType()).isEqualTo(1));
        assertThat(service.export(exportRequest(2027, "13101", "001")).content()).isEmpty();
        assertThat(service.export(exportRequest(2027, "13102", "002")).content()).isEmpty();
        assertThat(service.export(exportRequest(2027, "13103", "003")).content()).isEmpty();
        service.export(exportRequest(2027, "13104", "004"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT line_count FROM t_eltax_asset_export WHERE legal_entity_id = ? "
                        + "AND submission_group_code = '13101' ORDER BY id DESC LIMIT 1",
                Integer.class, ENTITY)).isZero();

        // 修正版が当年の最新になったので、翌年に元の提出先の減少は出ない
        AssetsView next = service.assets(ENTITY, 2028);
        assertThat(next.groups()).allMatch(g -> g.rows().isEmpty());
        assertThat(next.groups()).extracting(Group::groupCode).containsExactly("13104");
    }

    @Test
    void 当年に0件を出した後に処分へ直すと減少の修正版を出せる() {
        GlFixedAsset a = insert("FA-801", "架空後処分棚", "NORMAL", "300000", "13101", "001");
        service.export(exportRequest(2027, "13101", "001"));
        // 変わっていない年として0件を出す
        assertThat(service.export(exportRequest(2028, "13101", "001")).content()).isEmpty();

        // その後に前年末の処分だったと直すと、当年の修正版は減少になる
        jdbcTemplate.update("UPDATE t_fixed_asset SET disposal_date = '2027-12-31', "
                + "disposal_type = 'RETIREMENT', status = 'RETIRED' WHERE id = ?", a.getId());
        AssetsView view = service.assets(ENTITY, 2028);
        assertThat(group(view, "13101").rows()).singleElement().satisfies(r -> {
            assertThat(r.changeType()).isEqualTo(2);
            assertThat(r.changeReason()).isEqualTo(2);
        });
        var file = service.export(exportRequest(2028, "13101", "001"));
        assertThat(new String(file.content(), EtaxText.CSV_CHARSET).split("\r\n")).hasSize(1);

        // 減少の修正版が最新になったので、翌年はもう出ない
        assertThat(service.assets(ENTITY, 2029).groups())
                .allMatch(g -> g.rows().isEmpty());
    }

    @Test
    void 名称が全角30文字を超えると直す所を出してfileを作らない() {
        insert("FA-201", "架".repeat(31), "NORMAL", "500000", "13101", "001");
        AssetsView view = service.assets(ENTITY, 2027);
        Group g = group(view, "13101");
        assertThat(g.exportable()).isFalse();
        assertThat(g.issues()).extracting(i -> i.code()).contains("NAME_TOO_LONG");
        assertThatThrownBy(() -> service.export(exportRequest(2027, "13101", "001")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.etax.hasIssues");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_eltax_asset_export WHERE legal_entity_id = ?",
                Integer.class, ENTITY)).isZero();
    }

    @Test
    void 提出先が無い資産と車両は直す所と要確認に出る() {
        insert("FA-301", "架空椅子", "NORMAL", "300000", null, null);
        GlFixedAsset vehicle = insert("FA-302", "架空車両", "NORMAL", "2000000", "13101", "001");
        jdbcTemplate.update("UPDATE t_fixed_asset SET elt_depreciable_type = 5 WHERE id = ?", vehicle.getId());

        AssetsView view = service.assets(ENTITY, 2027);
        assertThat(view.groups()).anyMatch(g -> g.groupCode() == null
                && g.issues().stream().anyMatch(i -> "SUBMISSION_MISSING".equals(i.code())));
        assertThat(view.issues()).extracting(i -> i.code()).contains("VEHICLE_CONFIRM");
        assertThat(view.excludedAssets()).extracting(v -> v.assetCode()).contains("FA-302");
    }

    @Test
    void 台帳の拡張項目を更新でき他法人と他tenantは触れない() {
        GlFixedAsset a = insert("FA-401", "架空棚", "NORMAL", "300000", null, null);
        AssetUpdateRequest r = new AssetUpdateRequest();
        r.setEltDepreciableType(6);
        r.setEltSubmissionGroupCode("13101");
        r.setEltSubmissionOfficeCode("001");
        r.setEltSubmissionName("架空提出先");
        r.setEltReportFlag(1);
        r.setEltReportReason("架空の理由");
        r.setEltQuantity(3);
        r.setEltOwnerCode("OWN9");
        jdbcTemplate.update("UPDATE t_fixed_asset SET updated_at = '2020-01-01 00:00:00' WHERE id = ?",
                a.getId());
        var updated = service.updateAsset(a.getId(), r);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT updated_at FROM t_fixed_asset WHERE id = ?",
                java.sql.Timestamp.class, a.getId()))
                .isAfter(java.sql.Timestamp.valueOf("2020-01-01 00:00:00"));
        assertThat(updated.quantity()).isEqualTo(3);
        assertThat(updated.ownerCode()).isEqualTo("OWN9");
        assertThat(updated.reason()).isEqualTo("架空の理由");

        // 許可されていない法人は403
        assertThatThrownBy(() -> service.assets(OTHER_ENTITY, 2027))
                .isInstanceOf(BusinessException.class);
        // 他tenantの資産は更新できない
        jdbcTemplate.update("UPDATE t_fixed_asset SET tenant_id = 'other' WHERE id = ?", a.getId());
        assertThatThrownBy(() -> service.updateAsset(a.getId(), r))
                .isInstanceOf(BusinessException.class);
        // 提出先コードの形が違う依頼は400
        jdbcTemplate.update("UPDATE t_fixed_asset SET tenant_id = 'default' WHERE id = ?", a.getId());
        AssetUpdateRequest bad = new AssetUpdateRequest();
        bad.setEltSubmissionGroupCode("1310");
        bad.setEltSubmissionOfficeCode("001");
        bad.setEltQuantity(1);
        assertThatThrownBy(() -> service.updateAsset(a.getId(), bad))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.eltax.assetSubmissionInvalid");
    }

    @Test
    void 除売却済みで処分日が無い資産は直す所になってfileを作らない() {
        GlFixedAsset a = insert("FA-501", "架空除却済み棚", "NORMAL", "300000", "13101", "001");
        jdbcTemplate.update("UPDATE t_fixed_asset SET status = 'RETIRED' WHERE id = ?", a.getId());
        AssetsView view = service.assets(ENTITY, 2027);
        Group g = group(view, "13101");
        assertThat(g.exportable()).isFalse();
        assertThat(g.issues()).extracting(i -> i.code()).contains("DISPOSAL_DATE_MISSING");
        assertThatThrownBy(() -> service.export(exportRequest(2027, "13101", "001")))
                .isInstanceOf(BusinessException.class);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_eltax_asset_export WHERE legal_entity_id = ?",
                Integer.class, ENTITY)).isZero();
    }

    @Test
    void 上書きに理由が無い更新は断る() {
        GlFixedAsset a = insert("FA-502", "架空上書き棚", "NORMAL", "300000", "13101", "001");
        AssetUpdateRequest r = new AssetUpdateRequest();
        r.setEltSubmissionGroupCode("13101");
        r.setEltSubmissionOfficeCode("001");
        r.setEltReportFlag(0);
        r.setEltQuantity(1);
        assertThatThrownBy(() -> service.updateAsset(a.getId(), r))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("assetReportReasonRequired");
    }

    @Test
    void 画面が持ったversionと違う更新は409で何も変えず未送信は互換で通る() {
        GlFixedAsset a = insert("FA-601", "架空競合棚", "NORMAL", "300000", "13101", "001");
        // 一覧応答が画面へ version を渡す
        var listed = group(service.assets(ENTITY, 2027), "13101").assets().get(0);
        Integer held = listed.version();
        assertThat(held).isNotNull()
                .isEqualTo(jdbcTemplate.queryForObject(
                        "SELECT version FROM t_fixed_asset WHERE id = ?", Integer.class, a.getId()));

        // 一致すれば更新でき、応答の version は進む
        AssetUpdateRequest ok = new AssetUpdateRequest();
        ok.setEltSubmissionGroupCode("13101");
        ok.setEltSubmissionOfficeCode("001");
        ok.setEltSubmissionName("架空提出先・新");
        ok.setEltQuantity(2);
        ok.setVersion(held);
        var updated = service.updateAsset(a.getId(), ok);
        assertThat(updated.quantity()).isEqualTo(2);
        assertThat(updated.version()).isEqualTo(held + 1);

        // 古い画面（更新前の version）からの全項目上書きは409で、DBは変わらない
        AssetUpdateRequest stale = new AssetUpdateRequest();
        stale.setEltSubmissionGroupCode("13102");
        stale.setEltSubmissionOfficeCode("002");
        stale.setEltSubmissionName("架空提出先・旧画面");
        stale.setEltQuantity(9);
        stale.setEltOwnerCode("STALE");
        stale.setVersion(held);
        assertThatThrownBy(() -> service.updateAsset(a.getId(), stale))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessage()).contains("error.common.optimisticLock");
                });
        assertThat(jdbcTemplate.queryForObject(
                "SELECT elt_quantity FROM t_fixed_asset WHERE id = ?", Integer.class, a.getId())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT elt_submission_name FROM t_fixed_asset WHERE id = ?", String.class, a.getId()))
                .isEqualTo("架空提出先・新");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM t_fixed_asset WHERE id = ?", Integer.class, a.getId())).isEqualTo(held + 1);

        // scope が先: 他tenantは正しい version でも触れない（409ではなく403系で断る）
        jdbcTemplate.update("UPDATE t_fixed_asset SET tenant_id = 'other' WHERE id = ?", a.getId());
        AssetUpdateRequest scoped = new AssetUpdateRequest();
        scoped.setEltQuantity(1);
        scoped.setVersion(held + 1);
        assertThatThrownBy(() -> service.updateAsset(a.getId(), scoped))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isNotEqualTo(409));
        jdbcTemplate.update("UPDATE t_fixed_asset SET tenant_id = 'default' WHERE id = ?", a.getId());

        // version 未送信の旧クライアントは台帳と同じく互換で通る
        AssetUpdateRequest legacy = new AssetUpdateRequest();
        legacy.setEltSubmissionGroupCode("13101");
        legacy.setEltSubmissionOfficeCode("001");
        legacy.setEltQuantity(3);
        assertThat(service.updateAsset(a.getId(), legacy).quantity()).isEqualTo(3);
    }

    private static void loginAs(String role, String tenant) {
        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("user1");
        u.setPassword("dummy");
        u.setRole(role);
        u.setStatus(1);
        LoginUser login = new LoginUser(u, List.of(new SimpleGrantedAuthority("ROLE_" + role)), tenant);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, login.getAuthorities()));
    }
}
