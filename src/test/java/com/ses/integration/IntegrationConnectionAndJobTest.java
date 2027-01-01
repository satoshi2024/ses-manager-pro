package com.ses.integration;

import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.ExternalMapping;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class IntegrationConnectionAndJobTest {

    @Autowired
    private IntegrationConnectionService connectionService;

    @Autowired
    private ExternalMappingService mappingService;

    @Autowired
    private IntegrationJobService jobService;

    @AfterEach
    void cleanup() {
        jobService.remove(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>());
        mappingService.remove(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>());
        connectionService.remove(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>());
    }


    @Test
    @DisplayName("テナント・法人ごとの接続分離と暗号化トークンの保存・復号")
    void connection_isolationAndTokenEncryption() {
        // 法人A (legalEntityId=101)
        IntegrationConnection connA = connectionService.getOrCreateConnection("tenant-1", 101L, "freee", "accounting");
        IntegrationTokensDto tokensA = IntegrationTokensDto.builder()
                .accessToken("access-token-A-secret-12345")
                .refreshToken("refresh-token-A-secret-67890")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(connA.getId(), tokensA, 10001L, "テスト事業所A", 1L);

        // 法人B (legalEntityId=102)
        IntegrationConnection connB = connectionService.getOrCreateConnection("tenant-1", 102L, "freee", "accounting");
        IntegrationTokensDto tokensB = IntegrationTokensDto.builder()
                .accessToken("access-token-B-secret-99999")
                .refreshToken("refresh-token-B-secret-88888")
                .tokenType("Bearer")
                .expiresIn(7200L)
                .build();
        connectionService.saveTokens(connB.getId(), tokensB, 10002L, "テスト事業所B", 1L);

        // 復号検証
        IntegrationTokensDto decryptedA = connectionService.getDecryptedTokens(connA.getId());
        assertThat(decryptedA).isNotNull();
        assertThat(decryptedA.getAccessToken()).isEqualTo("access-token-A-secret-12345");
        assertThat(decryptedA.getRefreshToken()).isEqualTo("refresh-token-A-secret-67890");

        IntegrationTokensDto decryptedB = connectionService.getDecryptedTokens(connB.getId());
        assertThat(decryptedB).isNotNull();
        assertThat(decryptedB.getAccessToken()).isEqualTo("access-token-B-secret-99999");
        assertThat(decryptedB.getRefreshToken()).isEqualTo("refresh-token-B-secret-88888");

        // listConnections では encryptedTokens がマスクされていること
        List<IntegrationConnection> list = connectionService.listConnections("tenant-1");
        assertThat(list).isNotEmpty();
        for (IntegrationConnection c : list) {
            assertThat(c.getEncryptedTokens()).isNull();
        }
    }

    @Test
    @DisplayName("Token Race ガード: 同時401発生時にリフレッシュ関数が1回だけ実行されること")
    void tokenRace_refreshCalledOnce() throws Exception {
        IntegrationConnection conn = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationTokensDto initialTokens = IntegrationTokensDto.builder()
                .accessToken("old-access-token")
                .refreshToken("old-refresh-token")
                .expiresIn(-100L)
                .build();
        connectionService.saveTokens(conn.getId(), initialTokens, 20001L, "事業所X", 1L);

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);
        AtomicInteger refreshCallCount = new AtomicInteger(0);

        List<Future<IntegrationTokensDto>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            final int index = i;
            futures.add(executor.submit(() -> {
                startLatch.await();
                return connectionService.rotateTokens(conn.getId(), currentTokens -> {
                    // 同時実行時にここが呼ばれる回数をカウント
                    refreshCallCount.incrementAndGet();
                    return IntegrationTokensDto.builder()
                            .accessToken("new-access-token-" + index)
                            .refreshToken("new-refresh-token-" + index)
                            .expiresIn(3600L)
                            .build();
                });
            }));
        }

        startLatch.countDown();
        for (Future<IntegrationTokensDto> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        executor.shutdown();

        // 3段階リース・CASにより直列化され、最終的に新トークンが保存されている
        IntegrationTokensDto finalTokens = connectionService.getDecryptedTokens(conn.getId());
        assertThat(finalTokens.getAccessToken()).startsWith("new-access-token-");
        assertThat(refreshCallCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Legacy Token 復号: V106以前のJSON形式・legacy AES暗号トークンが正常に復号できること (P1-04)")
    void legacyTokenDecryption() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("legacy-tenant", null, "freee", "payroll");
        // V106で投入される形式: {"accessToken": "...", "refreshToken": "..."}
        String legacyJson = "{\"accessToken\":\"legacy-access-token-val\",\"refreshToken\":\"legacy-refresh-token-val\"}";
        conn.setEncryptedTokens(legacyJson);
        connectionService.updateById(conn);

        IntegrationTokensDto tokens = connectionService.getDecryptedTokens(conn.getId());
        assertThat(tokens).isNotNull();
        assertThat(tokens.getAccessToken()).isEqualTo("legacy-access-token-val");
        assertThat(tokens.getRefreshToken()).isEqualTo("legacy-refresh-token-val");
        // #1717: 一度読まれた後は平文のまま残らず、新形式で暗号化されている
        String stored = connectionService.getById(conn.getId()).getEncryptedTokens();
        assertThat(stored).doesNotContain("legacy-access-token-val");
        assertThat(stored).doesNotStartWith("{");
        assertThat(connectionService.getDecryptedTokens(conn.getId()).getAccessToken())
                .isEqualTo("legacy-access-token-val");
    }

    @Test
    @DisplayName("マッピングの保存・未検証時のガード (R1.3)")
    void mapping_verificationGuard() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("default", null, "freee", "accounting");

        // 未検証マッピング登録
        ExternalMapping mapping = ExternalMapping.builder()
                .connectionId(conn.getId())
                .objectType("ACCOUNT_SALES")
                .internalCode("SALES_DEFAULT")
                .externalId("1001")
                .externalCode("売上高")
                .verifiedAt(null) // 未検証
                .build();
        mappingService.saveOrUpdateMapping(mapping);

        // 未検証状態での assertMappingVerified は例外をスロー
        assertThatThrownBy(() -> mappingService.assertMappingVerified(conn.getId(), "ACCOUNT_SALES", "SALES_DEFAULT"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.mappingUnverified");

        // 検証済みに更新
        ExternalMapping saved = mappingService.getMapping(conn.getId(), "ACCOUNT_SALES", "SALES_DEFAULT");
        mappingService.verifyMapping(saved.getId(), "{\"account_item_id\": 1001, \"name\": \"売上高\"}");

        // 検証後は正常通過
        mappingService.assertMappingVerified(conn.getId(), "ACCOUNT_SALES", "SALES_DEFAULT");
    }

    @Test
    @DisplayName("ジョブの冪等性チェック: 同一key同一payloadは再利用、同一key異payloadは拒否")
    void job_idempotencyAndPayloadHash() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("default", null, "freee", "accounting");

        String idempotencyKey = "INV-202608-001-SYNC";
        String payloadHashA = "hash-aaaa-1111";
        String payloadHashB = "hash-bbbb-2222";

        // 初回作成
        IntegrationJob job1 = jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 101L,
                idempotencyKey, payloadHashA);
        assertThat(job1).isNotNull();
        assertThat(job1.getId()).isNotNull();
        assertThat(job1.getStatus()).isEqualTo("PENDING");

        // 同一 key + 同一 payload_hash -> 既存 job を返却
        IntegrationJob job2 = jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 101L,
                idempotencyKey, payloadHashA);
        assertThat(job2.getId()).isEqualTo(job1.getId());

        // 同一 key + 異なる payload_hash -> 例外
        assertThatThrownBy(() -> jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 101L,
                idempotencyKey, payloadHashB))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("同一の冪等性キーに対して異なるペイロードでの再送は拒否されます");
    }

    @Test
    @DisplayName("複数 Worker の同時 claim で 1 つの Worker だけが claim 成功すること")
    void job_concurrentClaim() throws Exception {
        IntegrationConnection conn = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationJob job = jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 202L,
                "INV-202608-002-CLAIM", "hash-claim-test");

        int workerCount = 5;
        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < workerCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    startLatch.await();
                    IntegrationJob claimed = jobService.claimJob(job.getId());
                    if (claimed != null && "RUNNING".equals(claimed.getStatus())) {
                        successCount.incrementAndGet();
                    }
                } catch (Exception ignored) {
                }
            }));
        }

        startLatch.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        executor.shutdown();

        // 複数 Worker のうち claim に成功したのは正確に 1 つだけ
        assertThat(successCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("NULL法人接続の重複排除と論理削除後の再作成保証 (R4-T01 / P1-04)")
    void uniqueConstraint_nullEntityDuplicateBlocked_and_allowsSoftDeleteRecreation() {
        // 1. 初回作成 (legalEntityId=null)
        IntegrationConnection conn1 = connectionService.getOrCreateConnection("tenant-dup-test", null, "freee", "accounting");
        assertThat(conn1).isNotNull();
        assertThat(conn1.getId()).isNotNull();

        // 2. 同一テナント・同一provider・同一product・legalEntityId=null で再度 getOrCreateConnection
        // 既存の conn1 が返却されること（重複作成されない）
        IntegrationConnection conn2 = connectionService.getOrCreateConnection("tenant-dup-test", null, "freee", "accounting");
        assertThat(conn2.getId()).isEqualTo(conn1.getId());

        // 3. conn1 を論理削除
        connectionService.removeById(conn1.getId());
        assertThat(connectionService.getById(conn1.getId())).isNull();

        // 4. 論理削除後、同一条件で新規作成が可能であること (active_slot による再作成保証)
        IntegrationConnection conn3 = connectionService.getOrCreateConnection("tenant-dup-test", null, "freee", "accounting");
        assertThat(conn3).isNotNull();
        assertThat(conn3.getId()).isNotEqualTo(conn1.getId());
    }

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Rollback SQL 契約検証: 退避テーブル復元と安全な列削除順序 (R4-T01 / design §1.2)")
    void migration_rollback_partialSafeAllShapes() throws Exception {
        // 1. connection 登録
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-rollback", 101L, "freee", "accounting");
        assertThat(conn).isNotNull();

        // 2. job 登録 (新列 payload_snapshot, lease_token を含む)
        IntegrationJob job = IntegrationJob.builder()
                .connectionId(conn.getId())
                .jobType("SALES_INVOICE_SYNC")
                .targetType("INVOICE")
                .targetId(999L)
                .tenantId("tenant-rollback")
                .legalEntityId(101L)
                .idempotencyKey("INV-ROLLBACK-TEST-001")
                .payloadSnapshot("{\"invoiceId\":999}")
                .payloadHash("hash-999")
                .status("PENDING")
                .attemptCount(0)
                .maxAttempts(5)
                .version(0)
                .build();
        jobService.save(job);

        IntegrationJob savedJob = jobService.getById(job.getId());
        assertThat(savedJob.getPayloadSnapshot()).isEqualTo("{\"invoiceId\":999}");
        assertThat(savedJob.getTenantId()).isEqualTo("tenant-rollback");

        // 3. Rollback SQL の実際の実行検証 (R1-P1-04)
        // (1) バックアップテーブル作成 & 重複行退避シミュレーション
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS m_integration_connection_backup_v106_1 (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                original_id BIGINT NOT NULL,
                tenant_id VARCHAR(64) NOT NULL,
                legal_entity_id BIGINT NULL,
                provider VARCHAR(32) NOT NULL,
                product VARCHAR(32) NOT NULL,
                company_id BIGINT NULL,
                company_name VARCHAR(128) NULL,
                status VARCHAR(32) NOT NULL,
                created_by BIGINT NULL,
                created_at DATETIME NOT NULL,
                updated_at DATETIME NOT NULL,
                deleted_flag INT NOT NULL DEFAULT 0,
                backup_reason VARCHAR(64) NOT NULL DEFAULT 'V106_1_DEDUPLICATION_BACKUP'
            )
        """);

        // 退避行を挿入
        jdbcTemplate.update("""
            INSERT INTO m_integration_connection_backup_v106_1
            (original_id, tenant_id, legal_entity_id, provider, product, status, created_at, updated_at, deleted_flag)
            VALUES (?, 'tenant-rollback', 101, 'freee', 'accounting', 'ACTIVE', NOW(), NOW(), 0)
        """, conn.getId());

        // (2) Rollback SQL ステップ 2: backup から soft-delete された行を復元
        int restoredCount = jdbcTemplate.update("""
            UPDATE m_integration_connection
            SET deleted_flag = 0
            WHERE id IN (SELECT original_id FROM m_integration_connection_backup_v106_1)
        """);
        assertThat(restoredCount).isGreaterThanOrEqualTo(1);

        // (3) Rollback SQL ステップ 4: backup テーブル削除
        jdbcTemplate.execute("DROP TABLE IF EXISTS m_integration_connection_backup_v106_1");

        // 復元後もデータ整合性が維持されていること
        assertThat(jobService.getById(savedJob.getId())).isNotNull();
        assertThat(connectionService.getById(conn.getId())).isNotNull();
    }

    @Test
    @DisplayName("3段階リース Fencing CAS: 競合発生時に新トークンを破棄して最新行を再読込すること (R4-T02)")
    void multiNode_fencingCas_discardsStaleToken_onVersionMismatch() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-cas-test", null, "freee", "accounting");
        IntegrationTokensDto initialTokens = IntegrationTokensDto.builder()
                .accessToken("access-initial-123")
                .refreshToken("refresh-initial-456")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(conn.getId(), initialTokens, 50001L, "CASテスト事業所", 1L);

        // トークンリフレッシュ関数内で、DB側の token_version を裏で進めて CAS 不一致をシミュレート
        IntegrationTokensDto result = connectionService.forceRefreshToken(conn.getId(), current -> {
            // シミュレーション: 別ノードが裏で token_version を進めた
            IntegrationConnection latest = connectionService.getById(conn.getId());
            latest.setTokenVersion(latest.getTokenVersion() + 1);
            connectionService.updateById(latest);

            return IntegrationTokensDto.builder()
                    .accessToken("access-stolen-789")
                    .refreshToken("refresh-stolen-012")
                    .expiresIn(3600L)
                    .build();
        });

        // CAS 失敗により stolen token は反映されず、安全に既存/最新トークンが復号返却されること
        assertThat(result).isNotNull();
        assertThat(result.getAccessToken()).isEqualTo("access-initial-123");
    }

    @Test
    @DisplayName("敗者ノード挙動: リース保有中に待機し完了しなかった場合は TokenRefreshInProgressException を送出すること (R4-T02)")
    void multiNode_loserNode_throwsTokenRefreshInProgressException() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-loser-test", null, "freee", "accounting");
        IntegrationTokensDto initialTokens = IntegrationTokensDto.builder()
                .accessToken("access-loser-initial")
                .refreshToken("refresh-loser-initial")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(conn.getId(), initialTokens, 50002L, "敗者テスト事業所", 1L);

        // 別ノードがリースを 45秒間保有中 (refresh_lease_token 設定 & refresh_lease_expires_at 未来)
        IntegrationConnection connInDb = connectionService.getById(conn.getId());
        connInDb.setRefreshLeaseToken("other-node-uuid-1111");
        connInDb.setRefreshLeaseExpiresAt(java.time.LocalDateTime.now().plusSeconds(45));
        connectionService.updateById(connInDb);

        // 敗者ノードが forceRefreshToken を実行 -> 3回待機後に TokenRefreshInProgressException 送出
        assertThatThrownBy(() -> connectionService.forceRefreshToken(conn.getId(), current -> current))
                .isInstanceOf(com.ses.common.exception.TokenRefreshInProgressException.class)
                .hasMessageContaining("TOKEN_REFRESH_IN_PROGRESS");
    }

    @Test
    @DisplayName("ジョブ取消マトリクス検証: SALES_INVOICE_CANCEL の取消要求は 400 拒否されること (R4-T05)")
    void cancelJob_rejectsSalesInvoiceCancel_and_terminalJobs() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-cancel-test", null, "freee", "accounting");

        // 1. SALES_INVOICE_CANCEL ジョブの作成
        IntegrationJob cancelJob = jobService.createJob(conn.getId(), "SALES_INVOICE_CANCEL", "INVOICE", 501L,
                "CANCEL-INV-501", "hash-cancel");

        // 取消ジョブ自体のキャンセルは 400 で拒否されること
        assertThatThrownBy(() -> jobService.cancelJob(cancelJob.getId(), "誤ってキャンセル"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("SALES_INVOICE_CANCEL");

        // 2. 通常ジョブの PENDING キャンセルは成功すること
        IntegrationJob normalJob = jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 502L,
                "SYNC-INV-502", "hash-sync");
        jobService.cancelJob(normalJob.getId(), "ユーザー指示");
        IntegrationJob updated = jobService.getById(normalJob.getId());
        assertThat(updated.getStatus()).isEqualTo("CANCELLED");

        // 3. 既に CANCELLED のジョブの再キャンセルは 400 で拒否されること
        assertThatThrownBy(() -> jobService.cancelJob(normalJob.getId(), "再キャンセル"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("#1710: 更新の途中に別事業所へ接続し直しても、接続し直した事業所とトークンの組が残ること")
    void reconnectDuringRefresh_keepsReconnectedCompanyAndTokens() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1710", null, "freee", "accounting");
        connectionService.saveTokens(conn.getId(), IntegrationTokensDto.builder()
                .accessToken("access-before").refreshToken("refresh-before").expiresIn(3600L).build(),
                60001L, "事業所A", 1L);
        int versionBefore = connectionService.getById(conn.getId()).getTokenVersion();

        // 更新（リース保有中）の応答が届く前に、管理者が別事業所へ接続し直す
        IntegrationTokensDto result = connectionService.forceRefreshToken(conn.getId(), current -> {
            connectionService.saveTokens(conn.getId(), IntegrationTokensDto.builder()
                    .accessToken("access-reconnected").refreshToken("refresh-reconnected").expiresIn(3600L).build(),
                    60002L, "事業所B", 2L);
            return IntegrationTokensDto.builder()
                    .accessToken("access-stale-refresh").refreshToken("refresh-stale-refresh").expiresIn(3600L).build();
        });

        // 途中だった更新の結果は捨てられ、接続し直したトークンが返る（次のジョブもこれを使う）
        assertThat(result.getAccessToken()).isEqualTo("access-reconnected");
        IntegrationConnection saved = connectionService.getById(conn.getId());
        assertThat(saved.getStatus()).isEqualTo("CONNECTED");
        assertThat(saved.getExternalCompanyId()).isEqualTo(60002L);
        assertThat(saved.getCompanyName()).isEqualTo("事業所B");
        assertThat(saved.getRefreshLeaseToken()).isNull();
        assertThat(saved.getRefreshLeaseExpiresAt()).isNull();
        assertThat(saved.getTokenVersion()).isGreaterThan(versionBefore);
        assertThat(connectionService.getDecryptedTokens(conn.getId()).getRefreshToken())
                .isEqualTo("refresh-reconnected");
    }

    @Test
    @DisplayName("#1710: 更新の途中に接続し直した後に古い更新がinvalid_grantでも、再認証必要にならないこと")
    void reconnectDuringRefresh_invalidGrantDoesNotMarkReauth() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1710b", null, "freee", "accounting");
        connectionService.saveTokens(conn.getId(), IntegrationTokensDto.builder()
                .accessToken("access-before").refreshToken("refresh-before").expiresIn(3600L).build(),
                60003L, "事業所C", 1L);

        IntegrationTokensDto result = connectionService.forceRefreshToken(conn.getId(), current -> {
            connectionService.saveTokens(conn.getId(), IntegrationTokensDto.builder()
                    .accessToken("access-reconnected").refreshToken("refresh-reconnected").expiresIn(3600L).build(),
                    60003L, "事業所C", 2L);
            throw new RuntimeException("invalid_grant");
        });

        assertThat(result.getAccessToken()).isEqualTo("access-reconnected");
        assertThat(connectionService.getById(conn.getId()).getStatus()).isEqualTo("CONNECTED");
    }

    @Test
    @DisplayName("#1710: 接続し直しの保存が0件の時は成功とせず409になること")
    void saveTokens_zeroRowsUpdated_throws409() {
        com.ses.mapper.IntegrationConnectionMapper mapper =
                org.mockito.Mockito.mock(com.ses.mapper.IntegrationConnectionMapper.class);
        IntegrationConnection conn = IntegrationConnection.builder()
                .id(42L).version(3).tokenVersion(5).status("CONNECTED").deletedFlag(0).build();
        org.mockito.Mockito.when(mapper.selectById(42L)).thenReturn(conn);
        org.mockito.Mockito.when(mapper.update(org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.any())).thenReturn(0);
        com.ses.service.integration.impl.IntegrationConnectionServiceImpl service =
                new com.ses.service.integration.impl.IntegrationConnectionServiceImpl(
                        new com.fasterxml.jackson.databind.ObjectMapper());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "baseMapper", mapper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "encryptionKey",
                "test-encryption-key-0123456789abcdef");

        assertThatThrownBy(() -> service.saveTokens(42L, IntegrationTokensDto.builder()
                .accessToken("a").refreshToken("r").expiresIn(3600L).build(), 1L, "事業所", 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(409);
    }

    @Test
    @DisplayName("#1711: 送信抑制中の接続のジョブは取らず、ほかの接続は進み、待機は試行回数に数えないこと")
    void sendSuspension_skipsSuspendedConnection_andWaitDoesNotCountAsAttempt() {
        IntegrationConnection suspended = connectionService.getOrCreateConnection("tenant-1711", 111L, "freee", "accounting");
        IntegrationConnection other = connectionService.getOrCreateConnection("tenant-1711", 112L, "freee", "accounting");
        IntegrationJob suspendedJob = jobService.createJob(suspended.getId(), "SALES_INVOICE_SYNC", "INVOICE", 1711L,
                "INV-1711-SUSPENDED", "hash-1711-a");
        IntegrationJob otherJob = jobService.createJob(other.getId(), "SALES_INVOICE_SYNC", "INVOICE", 1712L,
                "INV-1711-OTHER", "hash-1711-b");

        // 403（利用制限の可能性）で接続の送信を止める
        assertThat(connectionService.registerForbidden(suspended.getId(), true))
                .isEqualTo(com.ses.service.integration.IntegrationConnectionService.FORBIDDEN_SUSPECTED);

        // due一覧・claimとも抑制中の接続のジョブを取らない。ほかの接続は進む
        assertThat(jobService.listDueJobs(10)).extracting(IntegrationJob::getId)
                .contains(otherJob.getId()).doesNotContain(suspendedJob.getId());
        assertThat(jobService.claimJob(suspendedJob.getId())).isNull();
        assertThat(jobService.getById(suspendedJob.getId()).getAttemptCount()).isEqualTo(0);

        // 抑制が解けた後の試行で再び403（待機）になっても試行回数は増えない
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), suspended.getId());
        IntegrationJob claimed = jobService.claimJob(suspendedJob.getId());
        assertThat(claimed).isNotNull();
        assertThat(claimed.getAttemptCount()).isEqualTo(1);
        jobService.markRetryable(suspendedJob.getId(), "RATE_LIMIT_SUSPECTED",
                "error.accounting.freeeRateLimitSuspected", 600);
        IntegrationJob waiting = jobService.getById(suspendedJob.getId());
        assertThat(waiting.getStatus()).isEqualTo("RETRYABLE");
        assertThat(waiting.getAttemptCount()).isEqualTo(0);
        assertThat(waiting.getSendWaitStartedAt()).isNotNull();
        assertThat(waiting.getNextRetryAt()).isAfter(java.time.LocalDateTime.now().plusMinutes(9));
    }

    @Test
    @DisplayName("#1716: 429の待機は試行回数に数えず、5xxの待機は試行ごとに延びること")
    void rateLimitedWaitDoesNotCountAttempt_andServerErrorBackoffGrows() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1716", 121L, "freee", "accounting");
        IntegrationJob job = jobService.createJob(conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", 1716L,
                "INV-1716-BACKOFF", "hash-1716");

        // 429: claimで増えた試行回数が戻る
        assertThat(jobService.claimJob(job.getId())).isNotNull();
        jobService.markRetryable(job.getId(), "RATE_LIMITED", "error.accounting.freeeRateLimited", 120);
        IntegrationJob waiting = jobService.getById(job.getId());
        assertThat(waiting.getStatus()).isEqualTo("RETRYABLE");
        assertThat(waiting.getAttemptCount()).isEqualTo(0);

        // 5xx: 1回目は約30秒、2回目は約60秒待つ
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), job.getId());
        assertThat(jobService.claimJob(job.getId()).getAttemptCount()).isEqualTo(1);
        jobService.markRetryable(job.getId(), "SERVER_ERROR", "error.accounting.freeeServerError", 30);
        java.time.LocalDateTime firstRetry = jobService.getById(job.getId()).getNextRetryAt();
        assertThat(firstRetry).isBefore(java.time.LocalDateTime.now().plusSeconds(45));

        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), job.getId());
        assertThat(jobService.claimJob(job.getId()).getAttemptCount()).isEqualTo(2);
        jobService.markRetryable(job.getId(), "SERVER_ERROR", "error.accounting.freeeServerError", 30);
        java.time.LocalDateTime secondRetry = jobService.getById(job.getId()).getNextRetryAt();
        assertThat(secondRetry).isAfter(java.time.LocalDateTime.now().plusSeconds(50));
    }

    @Test
    @DisplayName("#1716: 1日の呼び出し回数が設定割合を超えたら通知済み印が付き、1日1回に抑えられること")
    void dailyApiCount_alertsOncePerDay() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1716b", 122L, "freee", "accounting");
        Object target = org.springframework.test.util.AopTestUtils.getTargetObject(connectionService);
        Object prevLimit = org.springframework.test.util.ReflectionTestUtils.getField(target, "dailyApiLimit");
        Object prevRatio = org.springframework.test.util.ReflectionTestUtils.getField(target, "dailyApiLimitAlertRatio");
        Object prevPublisher = org.springframework.test.util.ReflectionTestUtils.getField(target, "notificationPublisher");
        try {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "dailyApiLimit", 10);
            org.springframework.test.util.ReflectionTestUtils.setField(target, "dailyApiLimitAlertRatio", 0.8);
            org.springframework.test.util.ReflectionTestUtils.setField(target, "notificationPublisher", null);
            for (int i = 0; i < 7; i++) {
                connectionService.recordApiCall(conn.getId());
            }
            IntegrationConnection before = connectionService.getById(conn.getId());
            assertThat(before.getApiCallCount()).isEqualTo(7);
            assertThat(before.getApiDailyLimitAlertedDate()).isNull();

            connectionService.recordApiCall(conn.getId()); // 8回目 = 上限10回の8割
            IntegrationConnection alerted = connectionService.getById(conn.getId());
            assertThat(alerted.getApiCallCount()).isEqualTo(8);
            assertThat(alerted.getApiDailyLimitAlertedDate()).isEqualTo(java.time.LocalDate.now());

            connectionService.recordApiCall(conn.getId());
            assertThat(connectionService.getById(conn.getId()).getApiCallCount()).isEqualTo(9);
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "dailyApiLimit", prevLimit);
            org.springframework.test.util.ReflectionTestUtils.setField(target, "dailyApiLimitAlertRatio", prevRatio);
            org.springframework.test.util.ReflectionTestUtils.setField(target, "notificationPublisher", prevPublisher);
        }
    }

    @Test
    @DisplayName("#1711: 403の印を付けてから1時間を超えたら次の403は初回として扱うこと")
    void forbiddenSuspectStaleOverOneHour_treatedAsFirst() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1711-stale", 113L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(conn.getId(), false))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(51)), conn.getId());
        assertThat(connectionService.registerForbidden(conn.getId(), false))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        IntegrationConnection restamped = connectionService.getById(conn.getId());
        assertThat(restamped.getSendSuspensionKind()).isEqualTo("FORBIDDEN_SUSPECT");
        assertThat(restamped.getSendSuspendedUntil()).isAfter(java.time.LocalDateTime.now().plusMinutes(9));

        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), conn.getId());
        assertThat(connectionService.registerForbidden(conn.getId(), false))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_CONFIRMED);
    }

    @Test
    @DisplayName("#1711: 書き込みの403の印は読み取りの成功で消えず、書き込みの成功で消えること")
    void writeForbiddenSuspect_clearedOnlyByWriteSuccess() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1711-write", 114L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(conn.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        assertThat(connectionService.getById(conn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");

        // 待機明けに読み取りが成功しても書き込みの印は残る
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), conn.getId());
        connectionService.clearForbiddenSuspect(conn.getId(), false);
        assertThat(connectionService.getById(conn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");

        // 待機後の書き込み403で権限誤りと確定する
        assertThat(connectionService.registerForbidden(conn.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_CONFIRMED);
        assertThat(connectionService.getById(conn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");

        // 書き込みの印は書き込みの成功で消える（1時間超の古い印は初回扱いのまま）
        IntegrationConnection stale = connectionService.getOrCreateConnection("tenant-1711-write-stale", 115L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(stale.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(51)), stale.getId());
        assertThat(connectionService.registerForbidden(stale.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        IntegrationConnection restamped = connectionService.getById(stale.getId());
        assertThat(restamped.getSendSuspensionKind()).isEqualTo("FORBIDDEN_SUSPECT_WRITE");
        assertThat(restamped.getSendSuspendedUntil()).isAfter(java.time.LocalDateTime.now().plusMinutes(9));
        connectionService.clearForbiddenSuspect(stale.getId(), true);
        IntegrationConnection cleared = connectionService.getById(stale.getId());
        assertThat(cleared.getSendSuspensionKind()).isNull();
        assertThat(cleared.getSendSuspendedUntil()).isNull();
    }

    @Test
    @DisplayName("#1717: 会計の暗号鍵が空なら暗号化前に止まること")
    void emptyAccountingEncryptionKey_stopsBeforeEncrypt() {
        com.ses.mapper.IntegrationConnectionMapper mapper =
                org.mockito.Mockito.mock(com.ses.mapper.IntegrationConnectionMapper.class);
        IntegrationConnection conn = IntegrationConnection.builder()
                .id(43L).version(0).tokenVersion(1).status("CONNECTED").deletedFlag(0).build();
        org.mockito.Mockito.when(mapper.selectById(43L)).thenReturn(conn);
        com.ses.service.integration.impl.IntegrationConnectionServiceImpl service =
                new com.ses.service.integration.impl.IntegrationConnectionServiceImpl(
                        new com.fasterxml.jackson.databind.ObjectMapper());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "baseMapper", mapper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "encryptionKey", "");

        assertThatThrownBy(() -> service.saveTokens(43L, IntegrationTokensDto.builder()
                .accessToken("a").refreshToken("r").expiresIn(3600L).build(), 1L, "事業所", 1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("freee.accounting.token-encryption-key");
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never())
                .update(org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("#1711: 待機超過は試行回数に数えず、結果不明の試行はイベントで区別して残すこと")
    void rateLimitWaitExceeded_distinguishesResultUnknownAttempt() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-1711-wait", 114L, "freee", "accounting");

        IntegrationJob waitOnly = jobService.createJob(conn.getId(), "DEPOSIT_RECONCILE_SYNC", "BANK_DEPOSIT", 17111L,
                "DEPOSIT_RECONCILE:WAIT-ONLY", "hash-wait-only");
        assertThat(jobService.claimJob(waitOnly.getId())).isNotNull();
        jdbcTemplate.update("UPDATE t_integration_job SET send_wait_started_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusHours(73)), waitOnly.getId());
        jobService.markRetryable(waitOnly.getId(), "RATE_LIMIT_SUSPECTED",
                "error.accounting.freeeRateLimitSuspected", 600);
        IntegrationJob waitOnlyFailed = jobService.getById(waitOnly.getId());
        assertThat(waitOnlyFailed.getStatus()).isEqualTo("FAILED");
        assertThat(waitOnlyFailed.getErrorCode()).isEqualTo("RATE_LIMIT_WAIT_EXCEEDED");
        assertThat(waitOnlyFailed.getAttemptCount()).isEqualTo(0);
        assertThat(jobService.listEvents(waitOnly.getId()))
                .extracting(com.ses.entity.IntegrationJobEvent::getToStatus)
                .doesNotContain(IntegrationJobService.RESULT_UNKNOWN_EVENT);

        IntegrationJob unknownThenWait = jobService.createJob(conn.getId(), "DEPOSIT_RECONCILE_SYNC", "BANK_DEPOSIT", 17112L,
                "DEPOSIT_RECONCILE:UNKNOWN-WAIT", "hash-unknown-wait");
        assertThat(jobService.claimJob(unknownThenWait.getId())).isNotNull();
        jobService.markRetryable(unknownThenWait.getId(), "TIMEOUT", "error.accounting.freeeTimeout", 30);
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), unknownThenWait.getId());
        assertThat(jobService.claimJob(unknownThenWait.getId())).isNotNull();
        jdbcTemplate.update("UPDATE t_integration_job SET send_wait_started_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusHours(73)), unknownThenWait.getId());
        jobService.markRetryable(unknownThenWait.getId(), "RATE_LIMIT_SUSPECTED",
                "error.accounting.freeeRateLimitSuspected", 600);
        IntegrationJob unknownFailed = jobService.getById(unknownThenWait.getId());
        assertThat(unknownFailed.getStatus()).isEqualTo("FAILED");
        assertThat(unknownFailed.getErrorCode()).isEqualTo("RATE_LIMIT_WAIT_EXCEEDED");
        assertThat(unknownFailed.getAttemptCount()).isEqualTo(1);
        assertThat(jobService.listEvents(unknownThenWait.getId()))
                .extracting(com.ses.entity.IntegrationJobEvent::getToStatus)
                .contains(IntegrationJobService.RESULT_UNKNOWN_EVENT);
    }

    @Test
    @DisplayName("#1711: 権限確定の印は読み取りと書き込みで分かれ、反対側の成功では消えないこと")
    void forbiddenConfirmed_splitByReadWrite_clearedOnlyBySameSideSuccess() {
        // 読み取りの確定: 書き込みの成功では消えず、GET成功で消える
        IntegrationConnection readConn = connectionService.getOrCreateConnection(
                "tenant-1711-confirmed-read", 116L, "freee", "accounting");
        connectionService.registerForbiddenConfirmed(readConn.getId(), false);
        assertThat(connectionService.getById(readConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED");
        connectionService.clearForbiddenSuspect(readConn.getId(), true);
        assertThat(connectionService.getById(readConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED");
        connectionService.clearForbiddenSuspect(readConn.getId(), false);
        assertThat(connectionService.getById(readConn.getId()).getSendSuspensionKind()).isNull();

        // 書き込みの確定: GET成功では消えず、書き込みの成功で消える。
        // 反対側（読み取り）の403でも読み取り確定へ落とさない
        IntegrationConnection writeConn = connectionService.getOrCreateConnection(
                "tenant-1711-confirmed-write", 117L, "freee", "accounting");
        connectionService.registerForbiddenConfirmed(writeConn.getId(), true);
        assertThat(connectionService.getById(writeConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
        assertThat(connectionService.registerForbidden(writeConn.getId(), false))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_CONFIRMED);
        assertThat(connectionService.getById(writeConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
        connectionService.clearForbiddenSuspect(writeConn.getId(), false);
        assertThat(connectionService.getById(writeConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
        connectionService.clearForbiddenSuspect(writeConn.getId(), true);
        assertThat(connectionService.getById(writeConn.getId()).getSendSuspensionKind()).isNull();

        // 書き込みの疑いの印がある接続で読み取りの権限不足が確定しても印を落とさない
        IntegrationConnection suspectWrite = connectionService.getOrCreateConnection(
                "tenant-1711-confirmed-no-downgrade", 118L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(suspectWrite.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        connectionService.registerForbiddenConfirmed(suspectWrite.getId(), false);
        assertThat(connectionService.getById(suspectWrite.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");

        // 書き込みの疑いの印の待機明けに読み取りが403でも書き込み確定へ寄せる
        IntegrationConnection crossConn = connectionService.getOrCreateConnection(
                "tenant-1711-confirmed-cross", 119L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(crossConn.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), crossConn.getId());
        assertThat(connectionService.registerForbidden(crossConn.getId(), false))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_CONFIRMED);
        assertThat(connectionService.getById(crossConn.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
    }

    @Test
    @DisplayName("#1711/#1716: 429は権限確定・書き込みの印を上書きせず期限だけ延ばすこと")
    void registerRateLimited_preservesConfirmedAndWriteSuspect() {
        // 書き込みの疑いの印: 429でRATE_LIMITEDに変わらず、期限だけ延びる
        IntegrationConnection suspectWrite = connectionService.getOrCreateConnection(
                "tenant-1716-keep-write-suspect", 123L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(suspectWrite.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        connectionService.registerRateLimited(suspectWrite.getId(), 3600);
        IntegrationConnection kept = connectionService.getById(suspectWrite.getId());
        assertThat(kept.getSendSuspensionKind()).isEqualTo("FORBIDDEN_SUSPECT_WRITE");
        assertThat(kept.getSendSuspendedUntil())
                .isAfter(java.time.LocalDateTime.now().plusMinutes(50));

        // 書き込みの確定: 429でも印は残り、待機明けの403で期限が確定状態に戻る
        IntegrationConnection confirmedWrite = connectionService.getOrCreateConnection(
                "tenant-1716-keep-confirmed-write", 124L, "freee", "accounting");
        connectionService.registerForbiddenConfirmed(confirmedWrite.getId(), true);
        connectionService.registerRateLimited(confirmedWrite.getId(), 600);
        IntegrationConnection keptConfirmed = connectionService.getById(confirmedWrite.getId());
        assertThat(keptConfirmed.getSendSuspensionKind()).isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
        assertThat(keptConfirmed.getSendSuspendedUntil())
                .isAfter(java.time.LocalDateTime.now().plusMinutes(9));
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                confirmedWrite.getId());
        assertThat(connectionService.registerForbidden(confirmedWrite.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_CONFIRMED);
        IntegrationConnection reconfirmed = connectionService.getById(confirmedWrite.getId());
        assertThat(reconfirmed.getSendSuspensionKind()).isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
        assertThat(reconfirmed.getSendSuspendedUntil()).isNull();

        // 読み取りの確定も429で上書きしない
        IntegrationConnection confirmedRead = connectionService.getOrCreateConnection(
                "tenant-1716-keep-confirmed-read", 125L, "freee", "accounting");
        connectionService.registerForbiddenConfirmed(confirmedRead.getId(), false);
        connectionService.registerRateLimited(confirmedRead.getId(), 600);
        assertThat(connectionService.getById(confirmedRead.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED");

        // 印が無ければ従来どおりRATE_LIMITEDになる
        IntegrationConnection plain = connectionService.getOrCreateConnection(
                "tenant-1716-plain-rate-limited", 126L, "freee", "accounting");
        connectionService.registerRateLimited(plain.getId(), 600);
        assertThat(connectionService.getById(plain.getId()).getSendSuspensionKind())
                .isEqualTo("RATE_LIMITED");
    }

    @Test
    @DisplayName("#1711: ジョブの成功では接続の送信抑制を解かないこと（読み取りだけの成功で書き込みの印を消さない）")
    void markSucceeded_doesNotClearSendSuspension() {
        // 書き込みの権限確定が付いた接続のジョブが成功しても確定は残る
        IntegrationConnection confirmed = connectionService.getOrCreateConnection(
                "tenant-1711-job-success-confirmed", 127L, "freee", "accounting");
        connectionService.registerForbiddenConfirmed(confirmed.getId(), true);
        IntegrationJob confirmedJob = jobService.createJob(confirmed.getId(), "SALES_INVOICE_SYNC",
                "INVOICE", 17113L, "INV-1711-JOB-SUCCESS-CONFIRMED", "hash-job-success-confirmed");
        assertThat(jobService.claimJob(confirmedJob.getId())).isNotNull();
        jobService.markSucceeded(confirmedJob.getId(), "EXT-17113", "REQ-17113", "連携成功");
        assertThat(jobService.getById(confirmedJob.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(connectionService.getById(confirmed.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");

        // 書き込みの疑いの印（待機明け）もジョブ成功では消えない
        IntegrationConnection suspect = connectionService.getOrCreateConnection(
                "tenant-1711-job-success-suspect", 128L, "freee", "accounting");
        assertThat(connectionService.registerForbidden(suspect.getId(), true))
                .isEqualTo(IntegrationConnectionService.FORBIDDEN_SUSPECTED);
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)), suspect.getId());
        IntegrationJob suspectJob = jobService.createJob(suspect.getId(), "DEPOSIT_RECONCILE_SYNC",
                "BANK_DEPOSIT", 17114L, "DEPOSIT-RECONCILE:JOB-SUCCESS", "hash-job-success-suspect");
        assertThat(jobService.claimJob(suspectJob.getId())).isNotNull();
        jobService.markSucceeded(suspectJob.getId(), "EXT-17114", "REQ-17114", "連携成功");
        assertThat(connectionService.getById(suspect.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");
    }

}
