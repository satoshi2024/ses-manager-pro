package com.ses.service.impl;

import com.ses.entity.Engineer;
import com.ses.service.EngineerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #268: 編集で希望単価・所属組織などを空にして保存したら未設定（NULL）に戻ることを
 * H2上で検証する。画面は空欄を null で送るが、更新SQLが null 項目を除外していた。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
@com.ses.test.EnableDefaultTenantTestContext
class EngineerClearFieldsIntegrationTest {

    @Autowired
    private EngineerService engineerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Engineer saveEngineerWithOptionalFields() {
        Engineer e = new Engineer();
        e.setFullName("空欄化検証太郎");
        e.setEmploymentType("正社員");
        e.setStatus("Bench");
        e.setExperienceYears(5);
        e.setExpectedUnitPrice(new BigDecimal("800000"));
        e.setOrganizationId(7L);
        e.setCostCenterId(3L);
        e.setNearestStation("東京");
        e.setPrefecture("東京都");
        e.setRailwayCompany("JR山手線");
        e.setResumeSummary("経歴サマリ");
        e.setRemarks("IT31 BP商事株式会社\n\n未確定スキル（HR確認待ち）: Java、Spring");
        e.setPhone("090-0000-0000");
        e.setNationality("日本");
        assertTrue(engineerService.save(e));
        return engineerService.getById(e.getId());
    }

    @Test
    void 編集で空にした任意項目はNULL保存され対象外項目は残る() {
        Engineer saved = saveEngineerWithOptionalFields();

        // 一覧モーダルが送る形（空欄は null、経験年数だけ変更）
        Engineer update = new Engineer();
        update.setId(saved.getId());
        update.setVersion(saved.getVersion());
        update.setFullName(saved.getFullName());
        update.setEmploymentType("正社員");
        update.setStatus("Bench");
        update.setExperienceYears(6);
        update.setExpectedUnitPrice(null);
        update.setOrganizationId(null);
        update.setCostCenterId(null);
        update.setNearestStation("");
        update.setPrefecture(null);
        update.setRailwayCompany(null);
        update.setResumeSummary(null);
        update.setRemarks(null);

        assertTrue(engineerService.updateWithStatusGuard(update));

        Engineer after = engineerService.getById(saved.getId());
        assertNotNull(after);
        assertEquals(6, after.getExperienceYears(), "変更した項目は反映されること");
        assertNull(after.getExpectedUnitPrice(), "希望単価が未設定に戻ること");
        assertNull(after.getOrganizationId(), "所属組織が未設定に戻ること");
        assertNull(after.getCostCenterId(), "原価部門が未設定に戻ること");
        assertNull(after.getPrefecture(), "都道府県が未設定に戻ること");
        assertNull(after.getRailwayCompany(), "鉄道会社が未設定に戻ること");
        assertNull(after.getResumeSummary(), "経歴サマリが未設定に戻ること");
        assertNull(after.getRemarks(), "#1441: 備考を空にしたら未設定に戻ること");
        // フォームが送らない項目（電話・国籍）は巻き添えで消えないこと
        assertEquals("090-0000-0000", after.getPhone());
        assertEquals("日本", after.getNationality());

        Long nullCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_engineer WHERE id = ? AND expected_unit_price IS NULL "
                        + "AND organization_id IS NULL AND cost_center_id IS NULL",
                Long.class, saved.getId());
        assertEquals(1L, nullCount, "DB上もNULLになっていること");
    }

    @Test
    void 部分更新では未送信の任意項目が保持される() {
        Engineer saved = saveEngineerWithOptionalFields();

        // 氏名だけの部分更新（任意項目は未送信＝setterを呼ばない）
        Engineer update = new Engineer();
        update.setId(saved.getId());
        update.setVersion(saved.getVersion());
        update.setFullName("氏名だけ変更太郎");

        assertTrue(engineerService.updateWithStatusGuard(update));

        Engineer after = engineerService.getById(saved.getId());
        assertNotNull(after);
        assertEquals("氏名だけ変更太郎", after.getFullName());
        assertEquals(0, new BigDecimal("800000").compareTo(after.getExpectedUnitPrice()),
                "希望単価が黙って消えないこと");
        assertEquals(7L, after.getOrganizationId(), "所属組織が黙って消えないこと");
        assertEquals(3L, after.getCostCenterId(), "原価部門が黙って消えないこと");
        assertEquals(5, after.getExperienceYears());
        assertEquals("東京都", after.getPrefecture());
        assertEquals("JR山手線", after.getRailwayCompany());
        assertEquals("経歴サマリ", after.getResumeSummary());
        assertEquals("IT31 BP商事株式会社\n\n未確定スキル（HR確認待ち）: Java、Spring", after.getRemarks(),
                "#1441: 未送信の備考が黙って消えないこと");
    }

    @Test
    void DTOの出現判定で明示nullと未送信を区別できる() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        com.ses.dto.engineer.EngineerSaveDto partial = mapper.readValue(
                "{\"fullName\":\"部分送信太郎\"}", com.ses.dto.engineer.EngineerSaveDto.class);
        assertTrue(partial.getPresentAlwaysFields().isEmpty(),
                "未送信キーは出現記録に入らないこと");

        com.ses.dto.engineer.EngineerSaveDto explicitNull = mapper.readValue(
                "{\"fullName\":\"空欄化太郎\",\"expectedUnitPrice\":null,\"organizationId\":null,\"remarks\":null}",
                com.ses.dto.engineer.EngineerSaveDto.class);
        assertTrue(explicitNull.getPresentAlwaysFields().contains("expectedUnitPrice"));
        assertTrue(explicitNull.getPresentAlwaysFields().contains("organizationId"));
        assertTrue(explicitNull.getPresentAlwaysFields().contains("remarks"),
                "#1441: 備考の明示nullも出現記録に入ること");
    }

    @Test
    void updateById経路でも任意項目を空にできる() {
        Engineer saved = saveEngineerWithOptionalFields();
        saved.setExpectedUnitPrice(null);
        saved.setOrganizationId(null);
        saved.setExperienceYears(null);

        assertTrue(engineerService.updateById(saved));

        Engineer after = engineerService.getById(saved.getId());
        assertNotNull(after);
        assertNull(after.getExpectedUnitPrice());
        assertNull(after.getOrganizationId());
        assertNull(after.getExperienceYears());
        assertEquals("090-0000-0000", after.getPhone(), "対象外項目は残ること");
    }
}
