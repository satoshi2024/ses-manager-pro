package com.ses.concurrent;

import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.oneonone.OneOnOneRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1695: 機密メモの最初の保存が重なっても、両方の文が版として残ること。
 * 同じ文の再送では版が増えないこと。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:private-note-1695-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PrivateNoteFirstSave1695Test {

    @Autowired private OneOnOneRequestService oneOnOneService;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private JdbcTemplate jdbc;

    private long hrUserId;
    private final List<Long> engineerIds = new java.util.ArrayList<>();
    private final List<Long> oneOnOneIds = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        SysUser hr = SysUser.builder().username("hr1695-" + System.nanoTime()).password("x")
                .realName("HR").role("HR").status(1).tenantId("default").build();
        sysUserMapper.insert(hr);
        hrUserId = hr.getId();
        authenticate();
    }

    /**
     * 並行保存の検証はクラスTXではできない（別threadのcommitが見えない）ため、
     * 作った行をここで物理削除する。専用H2 DBと合わせ、共有DBへ残骸を残さない。
     */
    @AfterEach
    void tearDown() {
        try {
            for (Long oneOnOneId : oneOnOneIds) {
                String businessKey = "ONE_ON_ONE_PRIVATE:" + oneOnOneId;
                List<Long> documentIds = jdbc.queryForList(
                        "SELECT DISTINCT document_id FROM t_document_version WHERE business_key = ?",
                        Long.class, businessKey);
                jdbc.update("DELETE FROM t_document_version WHERE business_key = ?", businessKey);
                for (Long documentId : documentIds) {
                    jdbc.update("DELETE FROM t_document_link WHERE document_id = ?", documentId);
                    jdbc.update("DELETE FROM t_document_access_log WHERE document_id = ?", documentId);
                    jdbc.update("DELETE FROM t_document_hash_claim WHERE document_id = ?", documentId);
                    jdbc.update("DELETE FROM t_document WHERE id = ?", documentId);
                }
                jdbc.update("DELETE FROM t_one_on_one_request WHERE id = ?", oneOnOneId);
            }
            for (Long engineerId : engineerIds) {
                jdbc.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineerId);
                jdbc.update("DELETE FROM t_engineer WHERE id = ?", engineerId);
            }
            jdbc.update("DELETE FROM sys_user WHERE id = ?", hrUserId);
        } finally {
            oneOnOneIds.clear();
            engineerIds.clear();
            SecurityContextHolder.clearContext();
            AccountingTenantContextHolder.clear();
        }
    }

    private void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(hrUserId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));
    }

    private long createOneOnOne() {
        Engineer engineer = Engineer.builder().fullName("1695要員-" + System.nanoTime())
                .employmentType("正社員").status("Bench").tenantId("default").build();
        engineerMapper.insert(engineer);
        engineerIds.add(engineer.getId());
        jdbc.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        jdbc.update("INSERT INTO t_one_on_one_request (engineer_id, counterpart_user_id,"
                        + " candidate_dates_json, status) VALUES (?, ?, '[\"2026-08-10\"]', '申請')",
                engineer.getId(), hrUserId);
        Long oneOnOneId = jdbc.queryForObject(
                "SELECT MAX(id) FROM t_one_on_one_request WHERE engineer_id = ?",
                Long.class, engineer.getId());
        oneOnOneIds.add(oneOnOneId);
        return oneOnOneId;
    }

    private List<String> versionHashes(long oneOnOneId) {
        return jdbc.queryForList(
                "SELECT sha256 FROM t_document_version WHERE business_key = ? ORDER BY id",
                String.class, "ONE_ON_ONE_PRIVATE:" + oneOnOneId);
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void 最初のメモを違う文で保存すると両方が版として残り同じ文の再送では増えない() throws Exception {
        long id = createOneOnOne();
        var first = oneOnOneService.savePrivateNote(id, "Aさんの最初のメモ");
        assertNotNull(first.privateNoteRef());
        oneOnOneService.savePrivateNote(id, "Bさんの違うメモ");
        assertEquals(List.of(sha256("Aさんの最初のメモ"), sha256("Bさんの違うメモ")),
                versionHashes(id));

        oneOnOneService.savePrivateNote(id, "Bさんの違うメモ");
        assertEquals(2, versionHashes(id).size(), "同じ文の再送では版が増えない");
    }

    @Test
    void 最初のメモを同時に違う文で保存しても両方が版として残る() throws Exception {
        long id = createOneOnOne();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> a = executor.submit(() -> {
                AccountingTenantContextHolder.setTenantId("default");
                authenticate();
                start.await();
                oneOnOneService.savePrivateNote(id, "同時Aのメモ");
                return null;
            });
            Future<?> b = executor.submit(() -> {
                AccountingTenantContextHolder.setTenantId("default");
                authenticate();
                start.await();
                oneOnOneService.savePrivateNote(id, "同時Bのメモ");
                return null;
            });
            start.countDown();
            a.get(60, TimeUnit.SECONDS);
            b.get(60, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        List<String> hashes = versionHashes(id);
        assertEquals(2, hashes.size(), "どちらも成功し、両方の文が版として残る");
        assertTrue(hashes.contains(sha256("同時Aのメモ")));
        assertTrue(hashes.contains(sha256("同時Bのメモ")));
        assertNotNull(jdbc.queryForObject(
                "SELECT private_note_ref FROM t_one_on_one_request WHERE id = ?", String.class, id));
    }
}
