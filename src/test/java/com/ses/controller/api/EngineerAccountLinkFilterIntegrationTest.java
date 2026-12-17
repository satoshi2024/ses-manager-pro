package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.engineer.EngineerListDto;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 要員一覧の「ログインアカウント紐付け」絞り込みをH2上で検証する。
 *
 * <p>要員セルフサービス勤怠は紐付けが無いと要員側で常に403になるが、管理者には
 * 未紐付けの要員を探す手段が無かった。その絞り込みが実SQLで正しく効くことを固定する。
 *
 * <p>特に未紐付け側は {@code NOT IN (副問い合わせ)} であり、副問い合わせが1行も返さない
 * 場合に全件が返ること（＝空集合に対する NOT IN が TRUE）を明示的に確認する。ここを
 * 取り違えると「紐付けが1件も無い環境で未紐付け検索が0件になる」という、最も困る場面で
 * 黙って壊れる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
class EngineerAccountLinkFilterIntegrationTest {

    @Autowired
    private EngineerApiController controller;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long linkedEngineerId;
    private Long unlinkedEngineerId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        jdbcTemplate.update("DELETE FROM t_engineer_account_link");
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, tenant_id, employment_type, status, deleted_flag) "
                + "VALUES ('紐付け済太郎', 'default', '正社員', 'Bench', 0)");
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, tenant_id, employment_type, status, deleted_flag) "
                + "VALUES ('未紐付け花子', 'default', '正社員', 'Bench', 0)");
        linkedEngineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '紐付け済太郎'", Long.class);
        unlinkedEngineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '未紐付け花子'", Long.class);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private List<EngineerListDto> search(Boolean accountLinked) {
        return search(accountLinked, null);
    }

    private List<EngineerListDto> search(Boolean accountLinked, Boolean includeResigned) {
        ApiResult<Page<EngineerListDto>> result =
                controller.page(1, 100, null, null, null, null, null, null, accountLinked, includeResigned);
        return result.getData().getRecords();
    }

    private void link(Long engineerId, Long sysUserId) {
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, role, status, deleted_flag) "
                        + "VALUES (?, 'default', ?, 'test', '要員', 1, 0)",
                sysUserId, "link-user-" + sysUserId);
        jdbcTemplate.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) VALUES ('default', ?, ?)",
                engineerId, sysUserId);
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 紐付けが1件も無いとき未紐付け検索は全件を返す() {
        List<Long> ids = search(false).stream().map(e -> e.getId()).toList();

        assertTrue(ids.contains(linkedEngineerId), "紐付けが無いので両方とも未紐付け扱いになること");
        assertTrue(ids.contains(unlinkedEngineerId));
        assertTrue(search(true).isEmpty(), "紐付け済み検索は0件になること");
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 紐付け済みと未紐付けを分けて絞り込める() {
        link(linkedEngineerId, 9001L);

        List<Long> linkedIds = search(true).stream().map(e -> e.getId()).toList();
        assertEquals(List.of(linkedEngineerId), linkedIds);

        List<Long> unlinkedIds = search(false).stream().map(e -> e.getId()).toList();
        assertTrue(unlinkedIds.contains(unlinkedEngineerId));
        assertFalse(unlinkedIds.contains(linkedEngineerId));
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 退社済みは既定で一覧から外れ退社済みを表示で出る() {
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, tenant_id, employment_type, status, deleted_flag, resigned_at) "
                + "VALUES ('退社済み次郎', 'default', '正社員', '稼動中', 0, DATE '2026-12-01')");
        Long resignedId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '退社済み次郎'", Long.class);

        assertFalse(search(null).stream().map(EngineerListDto::getId).toList().contains(resignedId),
                "既定では退社済みを出さないこと");
        assertTrue(search(null, true).stream().map(EngineerListDto::getId).toList().contains(resignedId),
                "管理者の「退社済みを表示」では出ること");
    }

    @Test
    @WithMockUser(username = "sales", roles = "営業")
    void 営業が退社済みを表示を付けても退社済みは出ない() {
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, tenant_id, employment_type, status, deleted_flag, resigned_at) "
                + "VALUES ('退社済み三郎', 'default', '正社員', '稼動中', 0, DATE '2026-12-01')");
        Long resignedId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '退社済み三郎'", Long.class);

        assertFalse(search(null, true).stream().map(EngineerListDto::getId).toList().contains(resignedId),
                "管理者・人事以外では退社済みを表示できないこと");
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 絞り込み未指定なら両方返り各行に紐付け有無が付く() {
        link(linkedEngineerId, 9001L);

        List<EngineerListDto> all = search(null);
        assertTrue(all.size() >= 2);
        for (EngineerListDto dto : all) {
            if (dto.getId().equals(linkedEngineerId)) {
                assertTrue(dto.getAccountLinked(), "紐付け済みの行は true");
            } else if (dto.getId().equals(unlinkedEngineerId)) {
                assertFalse(dto.getAccountLinked(), "未紐付けの行は false");
            }
        }
    }
}
