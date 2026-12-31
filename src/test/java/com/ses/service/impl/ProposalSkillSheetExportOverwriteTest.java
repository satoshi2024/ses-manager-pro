package com.ses.service.impl;

import com.ses.dto.file.StoredFile;
import com.ses.entity.Proposal;
import com.ses.mapper.ProposalMapper;
import com.ses.service.FileStorageService;
import com.ses.service.skillsheet.SkillSheetGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * #1687: スキルシート生成中に別の操作で変わった提案の状態・単価・メール文・備考を、
 * 出力の最後の保存が読取時点の古い値で書き戻さないこと。
 * 生成（モック）の副作用で「生成中の別transactionのcommit」を再現する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@org.springframework.test.context.jdbc.Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class ProposalSkillSheetExportOverwriteTest {

    @Autowired
    private ProposalServiceImpl proposalService;
    @Autowired
    private ProposalMapper proposalMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private SkillSheetGenerator skillSheetGenerator;
    @MockitoBean
    private FileStorageService fileStorageService;

    private Proposal seedProposal() {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', '出力競合要員', '正社員', 'Bench')");
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '出力競合要員'", Long.class);
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('出力競合顧客')");
        long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = '出力競合顧客'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES ('出力競合案件', ?)",
                customerId);
        long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = '出力競合案件'", Long.class);
        Proposal p = new Proposal();
        p.setEngineerId(engineerId);
        p.setProjectId(projectId);
        p.setStatus("結果待ち");
        p.setProposedUnitPrice(new BigDecimal("500000"));
        p.setProposalEmailText("旧メール文");
        p.setRemarks("旧備考");
        proposalMapper.insert(p);
        return p;
    }

    @Test
    void 生成中に成約と編集が入っても出力はファイル名だけを書く() {
        Proposal p = seedProposal();
        // 生成の間に別transactionが成約＋単価・メール文・備考の編集をcommitした状態を再現する
        when(skillSheetGenerator.generatePdf(anyLong(), any())).thenAnswer(invocation -> {
            jdbcTemplate.update("UPDATE t_proposal SET status = '成約', proposed_unit_price = 600000, "
                    + "proposal_email_text = '新メール文', remarks = '新備考', "
                    + "closed_at = CURRENT_TIMESTAMP WHERE id = ?", p.getId());
            return new byte[]{1, 2, 3};
        });
        StoredFile stored = new StoredFile();
        stored.setStoredName("skillsheet-new.pdf");
        when(fileStorageService.store(any(byte[].class), any(), any())).thenReturn(stored);

        String result = proposalService.exportAndSaveSkillSheet(p.getId(), false, null, "PDF");

        assertEquals("skillsheet-new.pdf", result);
        Proposal after = proposalMapper.selectById(p.getId());
        assertEquals("成約", after.getStatus(), "成約が古い状態へ戻らない");
        assertEquals(0, new BigDecimal("600000").compareTo(after.getProposedUnitPrice()),
                "単価の編集が残る");
        assertEquals("新メール文", after.getProposalEmailText(), "メール文の編集が残る");
        assertEquals("新備考", after.getRemarks(), "備考の編集が残る");
        assertNotNull(after.getClosedAt());
        assertEquals("skillsheet-new.pdf", after.getSkillSheetPath(), "ファイル名は新しい値になる");
    }

    @Test
    void 出力だけなら従来どおりファイル名が保存される() {
        Proposal p = seedProposal();
        when(skillSheetGenerator.generatePdf(anyLong(), any())).thenReturn(new byte[]{1});
        StoredFile stored = new StoredFile();
        stored.setStoredName("skillsheet-only.pdf");
        when(fileStorageService.store(any(byte[].class), any(), any())).thenReturn(stored);

        proposalService.exportAndSaveSkillSheet(p.getId(), false, null, "PDF");

        Proposal after = proposalMapper.selectById(p.getId());
        assertEquals("結果待ち", after.getStatus());
        assertEquals("skillsheet-only.pdf", after.getSkillSheetPath());
    }
}
