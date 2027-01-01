package com.ses.service.integration.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.IntegrationConnection;
import com.ses.mapper.IntegrationConnectionMapper;
import com.ses.service.integration.IntegrationConnectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationConnectionServiceImpl
        extends ServiceImpl<IntegrationConnectionMapper, IntegrationConnection>
        implements IntegrationConnectionService {

    private final ObjectMapper objectMapper;
    private final Map<Long, ReentrantLock> connectionLocks = new ConcurrentHashMap<>();

    /**
     * 会計接続tokenの暗号鍵（{@code freee.accounting.token-encryption-key}）。
     * 専用鍵（FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY）未指定時は給与接続と同じ共通鍵
     * {@code freee.token-encryption-key} を使う。専用鍵が空文字の場合は共通鍵へ戻らず、
     * {@link #encrypt(String)} が暗号化前に止まる（空鍵のゼロ埋め鍵で暗号化しない）。
     */
    @Value("${freee.accounting.token-encryption-key:${FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY:${freee.token-encryption-key:}}}")
    private String encryptionKey;

    @Override
    public IntegrationConnection getConnection(String tenantId, Long legalEntityId, String provider, String product) {
        LambdaQueryWrapper<IntegrationConnection> wrapper = new LambdaQueryWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getTenantId, tenantId != null ? tenantId : "default")
                .eq(IntegrationConnection::getProvider, provider)
                .eq(IntegrationConnection::getProduct, product);

        if (legalEntityId != null) {
            wrapper.eq(IntegrationConnection::getLegalEntityId, legalEntityId);
        } else {
            wrapper.isNull(IntegrationConnection::getLegalEntityId);
        }

        return getOne(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationConnection getOrCreateConnection(String tenantId, Long legalEntityId, String provider, String product) {
        IntegrationConnection existing = getConnection(tenantId, legalEntityId, provider, product);
        if (existing != null) {
            return existing;
        }

        IntegrationConnection conn = IntegrationConnection.builder()
                .tenantId(tenantId != null ? tenantId : "default")
                .legalEntityId(legalEntityId)
                .provider(provider)
                .product(product)
                .status("DISCONNECTED")
                .version(0)
                .build();
        save(conn);
        return conn;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveTokens(Long connectionId, IntegrationTokensDto tokens, Long companyId, String companyName, Long connectedBy) {
        IntegrationConnection conn = getById(connectionId);
        if (conn == null) {
            throw new BusinessException(400, "接続情報が存在しません (id=" + connectionId + ")");
        }

        String encrypted;
        try {
            String json = objectMapper.writeValueAsString(tokens);
            encrypted = encrypt(json);
        } catch (IllegalStateException e) {
            // 空の暗号鍵など設定誤りは原因が分かるようそのまま伝える
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Tokens JSON serialization / encryption failed", e);
        }

        LocalDateTime expiresAt = null;
        if (tokens.getExpiresIn() != null) {
            expiresAt = LocalDateTime.now().plusSeconds(tokens.getExpiresIn());
        }

        // #1710: 接続し直しの保存は、更新中（リース保有中）のトークン更新より優先する。
        // token_version を進めてリースを消すことで、途中だった更新の確定CAS
        // （token_version＋リース照合）を必ず失敗させ、古い結果で上書きさせない。
        // 事業所とトークンも同じUPDATEで切り替えるため、組がずれることはない。
        // 読んだ version との照合で、保存の直前に別の更新が確定していた場合は
        // 0件となり、成功と表示せず409で接続し直しを促す。
        LocalDateTime now = LocalDateTime.now();
        int observedVersion = conn.getVersion() != null ? conn.getVersion() : 0;
        int nextTokenVersion = (conn.getTokenVersion() != null ? conn.getTokenVersion() : 1) + 1;
        LambdaUpdateWrapper<IntegrationConnection> update = new LambdaUpdateWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getId, connectionId)
                .eq(IntegrationConnection::getVersion, observedVersion)
                .eq(IntegrationConnection::getDeletedFlag, 0)
                .set(IntegrationConnection::getEncryptedTokens, encrypted)
                .set(IntegrationConnection::getExpiresAt, expiresAt)
                .set(IntegrationConnection::getLastRefreshedAt, now)
                .set(IntegrationConnection::getStatus, "CONNECTED")
                .set(IntegrationConnection::getConnectedBy, connectedBy)
                .set(IntegrationConnection::getConnectedAt, now)
                .set(IntegrationConnection::getTokenVersion, nextTokenVersion)
                .set(IntegrationConnection::getRefreshLeaseToken, null)
                .set(IntegrationConnection::getRefreshLeaseExpiresAt, null)
                // 接続し直したら送信抑制も解く（新しい接続・権限で送り直せる。#1711）
                .set(IntegrationConnection::getSendSuspendedUntil, null)
                .set(IntegrationConnection::getSendSuspensionKind, null)
                .set(IntegrationConnection::getVersion, observedVersion + 1);
        if (companyId != null) {
            update.set(IntegrationConnection::getExternalCompanyId, companyId);
        }
        if (companyName != null && !companyName.isBlank()) {
            update.set(IntegrationConnection::getCompanyName, companyName);
        }
        if (baseMapper.update(null, update) == 0) {
            throw new BusinessException(409, "接続情報が更新されています。もう一度接続してください。");
        }
    }

    @Override
    public IntegrationTokensDto getDecryptedTokens(Long connectionId) {
        IntegrationConnection conn = getById(connectionId);
        if (conn == null || conn.getEncryptedTokens() == null || conn.getEncryptedTokens().isBlank()) {
            return null;
        }
        return decryptTokens(conn);
    }

    /**
     * 同一読取結果(1回のSELECT)から暗号文と token_version を復号・解決する。
     * 401時の観測バージョンとヘッダートークンの不一致窓を排除する (R1-P1-03)。
     */
    private IntegrationTokensDto decryptTokens(IntegrationConnection conn) {
        String encrypted = conn.getEncryptedTokens().trim();

        // 1. JSON形式の互換判定（V106で移行された旧フォーマット: {"accessToken": "iv:cipher", ...} または平文JSON）
        if (encrypted.startsWith("{") && encrypted.endsWith("}")) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = objectMapper.readValue(encrypted, Map.class);
                String accessEnc = map.get("accessToken") != null ? map.get("accessToken").toString() : null;
                String refreshEnc = map.get("refreshToken") != null ? map.get("refreshToken").toString() : null;

                String accessToken = decryptLegacyOrPlain(conn.getId(), accessEnc);
                String refreshToken = decryptLegacyOrPlain(conn.getId(), refreshEnc);

                IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                        .accessToken(accessToken)
                        .refreshToken(refreshToken)
                        .build();
                // #1717: 平文・旧形式のトークンは、読んだ時点で新形式へ暗号化し直す。
                // 次の更新まで平文のまま残さない。token_versionとリースは変えず、
                // 読んだ暗号文（平文）のままのときだけ置き換える（並行する接続し直し・
                // 更新の結果を上書きしない）。
                reencryptLegacyTokens(conn, tokens);
                return tokens;
            } catch (Exception e) {
                log.warn("Failed to parse/decrypt legacy JSON tokens for connectionId={}: {}", conn.getId(), e.getMessage());
                markReauthRequired(conn.getId());
                throw new BusinessException(401, "認証情報の復号に失敗しました。再接続を行ってください。");
            }
        }

        // 2. 新フォーマット (Base64URL(12-byte IV + GCM ciphertext) of IntegrationTokensDto JSON)
        try {
            String decryptedJson = decrypt(encrypted);
            return objectMapper.readValue(decryptedJson, IntegrationTokensDto.class);
        } catch (Exception e) {
            log.error("Failed to decrypt new-format tokens for connectionId={}", conn.getId(), e);
            markReauthRequired(conn.getId());
            throw new BusinessException(401, "認証情報の復号に失敗しました。再接続を行ってください。");
        }
    }

    @Override
    public com.ses.dto.accounting.TokenSnapshot getTokenSnapshot(Long connectionId) {
        IntegrationConnection conn = getById(connectionId);
        if (conn == null || conn.getEncryptedTokens() == null || conn.getEncryptedTokens().isBlank()) {
            return null;
        }
        // 同一読取結果から復号する (2回読取による version/token 不整合窓の排除: R1-P1-03)
        IntegrationTokensDto tokens = decryptTokens(conn);
        if (tokens == null) {
            return null;
        }
        return com.ses.dto.accounting.TokenSnapshot.builder()
                .connectionId(conn.getId())
                .accessToken(tokens.getAccessToken())
                .refreshToken(tokens.getRefreshToken())
                .tokenVersion(conn.getTokenVersion() != null ? conn.getTokenVersion() : 1)
                .build();
    }

    /** 旧形式・平文トークンを新形式で暗号化し直す（#1717）。失敗しても読取自体は成功させる。 */
    private void reencryptLegacyTokens(IntegrationConnection conn, IntegrationTokensDto tokens) {
        try {
            String encrypted = encrypt(objectMapper.writeValueAsString(tokens));
            int updated = baseMapper.update(null, new LambdaUpdateWrapper<IntegrationConnection>()
                    .eq(IntegrationConnection::getId, conn.getId())
                    .eq(IntegrationConnection::getEncryptedTokens, conn.getEncryptedTokens())
                    .eq(IntegrationConnection::getDeletedFlag, 0)
                    .set(IntegrationConnection::getEncryptedTokens, encrypted));
            if (updated == 1) {
                log.info("旧形式・平文の会計トークンを暗号化し直しました: connectionId={}", conn.getId());
            }
        } catch (Exception e) {
            log.warn("旧形式・平文トークンの再暗号化に失敗しました: connectionId={} error_type={}",
                    conn.getId(), e.getClass().getSimpleName());
        }
    }

    private String decryptLegacyOrPlain(Long connectionId, String cipherOrPlain) {
        if (cipherOrPlain == null || cipherOrPlain.isBlank()) return null;
        if (!cipherOrPlain.contains(":")) {
            return cipherOrPlain; // plain text
        }
        try {
            String[] p = cipherOrPlain.split(":");
            if (p.length == 2) {
                byte[] iv = Base64.getDecoder().decode(p[0]);
                byte[] cipherText = Base64.getDecoder().decode(p[1]);
                byte[] keyBytes = Arrays.copyOf(encryptionKey.getBytes(StandardCharsets.UTF_8), 32);
                SecretKeySpec keySpec = new SecretKeySpec(keyBytes, "AES");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, iv));
                byte[] plain = cipher.doFinal(cipherText);
                return new String(plain, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            log.error("Legacy decryption failed for connectionId={}: {}", connectionId, e.getMessage());
            markReauthRequired(connectionId);
            throw new BusinessException(401, "旧トークンの復号に失敗しました。再接続が必要です。");
        }
        throw new BusinessException(401, "不正なトークン形式です。再接続を行ってください。");
    }

    private void markReauthRequired(Long connectionId) {
        try {
            IntegrationConnection conn = getById(connectionId);
            if (conn != null && !"REAUTH_REQUIRED".equals(conn.getStatus())) {
                conn.setStatus("REAUTH_REQUIRED");
                updateById(conn);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public IntegrationTokensDto rotateTokens(Long connectionId, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn) {
        return doRotateTokens(connectionId, null, refreshFn, false);
    }

    @Override
    public IntegrationTokensDto forceRefreshToken(Long connectionId, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn) {
        return doRotateTokens(connectionId, null, refreshFn, true);
    }

    @Override
    public IntegrationTokensDto forceRefreshToken(Long connectionId, Integer observedTokenVersion, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn) {
        return doRotateTokens(connectionId, observedTokenVersion, refreshFn, true);
    }

    private IntegrationTokensDto doRotateTokens(Long connectionId,
                                                Integer observedTokenVersionArg,
                                                Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn,
                                                boolean force) {
        ReentrantLock lock = connectionLocks.computeIfAbsent(connectionId, k -> new ReentrantLock());
        lock.lock();
        try {
            // 1. 現在行の読み込み (Non-locking)
            IntegrationConnection conn = baseMapper.selectCurrentState(connectionId);
            if (conn == null) {
                throw new BusinessException(400, "接続情報が存在しません (id=" + connectionId + ")");
            }

            int currentDbVersion = conn.getTokenVersion() != null ? conn.getTokenVersion() : 1;

            // observedTokenVersionArg が指定されており、DB 現在版がそれより新しい場合、
            // 既に他ノード/スレッドによってトークンが更新完了しているため OAuth 呼び出しをスキップして最新トークンを即返却 (P1-03)
            if (observedTokenVersionArg != null && currentDbVersion > observedTokenVersionArg) {
                log.info("Token for connectionId={} was already refreshed by another node (observedVersion={}, currentDbVersion={}), reusing updated tokens",
                        connectionId, observedTokenVersionArg, currentDbVersion);
                return getDecryptedTokens(connectionId);
            }

            // force == false の場合、既に他ノード/スレッドによって更新済みなら再リフレッシュをスキップ
            if (!force && conn.getExpiresAt() != null && conn.getExpiresAt().isAfter(LocalDateTime.now().plusSeconds(30))) {
                log.info("Token for connectionId={} was already refreshed, skipping refreshFn", connectionId);
                return getDecryptedTokens(connectionId);
            }

            int observedTokenVersion = currentDbVersion;
            String workerUuid = java.util.UUID.randomUUID().toString();
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime leaseExpiresAt = now.plusSeconds(45);

            // Step 1: 排他リース獲得 CAS (短期 DB 操作、HTTP 前に完了)
            int leaseClaimed = baseMapper.claimRefreshLeaseCas(connectionId, observedTokenVersion, workerUuid, leaseExpiresAt, now);
            if (leaseClaimed == 0) {
                // 敗者ノード: 他ノードがリース保有中または既に更新完了
                // バックオフ待機: 500ms, 1000ms, 2000ms (計3回、合計最大 3.5秒)
                long[] backoffs = {500, 1000, 2000};
                for (long sleepMs : backoffs) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new com.ses.common.exception.TokenRefreshInProgressException(connectionId);
                    }

                    IntegrationConnection state = baseMapper.selectCurrentState(connectionId);
                    if (state != null) {
                        int currentVersion = state.getTokenVersion() != null ? state.getTokenVersion() : 1;
                        if (currentVersion > observedTokenVersion) {
                            // 他ノードが更新完了 -> 確定トークンを復号して返却
                            log.info("Node won by another worker, token_version advanced from {} to {}. Using new tokens.",
                                    observedTokenVersion, currentVersion);
                            return getDecryptedTokens(connectionId);
                        }
                        if (state.getRefreshLeaseExpiresAt() == null || state.getRefreshLeaseExpiresAt().isBefore(LocalDateTime.now())) {
                            // リースが失効した -> 自ノードで再試行
                            observedTokenVersion = currentVersion;
                            now = LocalDateTime.now();
                            leaseExpiresAt = now.plusSeconds(45);
                            leaseClaimed = baseMapper.claimRefreshLeaseCas(connectionId, observedTokenVersion, workerUuid, leaseExpiresAt, now);
                            if (leaseClaimed == 1) {
                                break;
                            }
                        }
                    }
                }

                if (leaseClaimed == 0) {
                    log.warn("Token refresh still in progress by another node after 3 backoffs (connectionId={}). Throwing TokenRefreshInProgressException", connectionId);
                    throw new com.ses.common.exception.TokenRefreshInProgressException(connectionId);
                }
            }

            // Step 2: 外部 OAuth トークン更新 (DB トランザクション外、10s timeout)
            IntegrationTokensDto current = getDecryptedTokens(connectionId);
            IntegrationTokensDto refreshed;
            try {
                refreshed = refreshFn.apply(current);
            } catch (Exception e) {
                log.error("Token refresh HTTP call failed for connectionId={}: error_type={}", connectionId, e.getClass().getSimpleName());
                String msg = e.getMessage();
                if (msg != null && msg.contains("invalid_grant")) {
                    // #1710: 更新の途中で接続し直されていたら（token_version／リースが変わっていたら）
                    // 新しい接続を再認証必要にしない。CASが0件なら接続し直し側が勝っている。
                    int marked = baseMapper.markReauthRequiredCas(
                            connectionId, observedTokenVersion, workerUuid, LocalDateTime.now());
                    if (marked == 0) {
                        log.info("接続し直しが先に確定していたため再認証必要への遷移を捨てます: connectionId={}", connectionId);
                        return getDecryptedTokens(connectionId);
                    }
                } else {
                    // 一時的な失敗ではリースを残さず、次の更新がすぐ試せるようにする（自分のリースだけ消す）。
                    baseMapper.releaseRefreshLeaseCas(connectionId, workerUuid, LocalDateTime.now());
                }
                throw new BusinessException(401, "外部連携のトークン更新に失敗しました");
            }
            if (refreshed == null) {
                baseMapper.releaseRefreshLeaseCas(connectionId, workerUuid, LocalDateTime.now());
                return current;
            }

            // Step 3: 新トークン確定 Fencing CAS (短期 DB 操作)
            String encrypted;
            try {
                String json = objectMapper.writeValueAsString(refreshed);
                encrypted = encrypt(json);
            } catch (Exception e) {
                throw new RuntimeException("Tokens JSON serialization / encryption failed", e);
            }

            LocalDateTime expiresAt = null;
            if (refreshed.getExpiresIn() != null) {
                expiresAt = LocalDateTime.now().plusSeconds(refreshed.getExpiresIn());
            }

            int committed = baseMapper.commitRefreshTokenCas(
                    connectionId, observedTokenVersion, workerUuid, encrypted, expiresAt, LocalDateTime.now());

            if (committed == 1) {
                log.info("Token refresh succeeded and committed via CAS for connectionId={}, new token_version={}",
                        connectionId, observedTokenVersion + 1);
                return refreshed;
            } else {
                log.warn("Token refresh fencing CAS failed for connectionId={} (lease expired or stolen). Discarding new token and reloading state.", connectionId);
                return getDecryptedTokens(connectionId);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long connectionId, String status) {
        IntegrationConnection conn = getById(connectionId);
        if (conn != null) {
            conn.setStatus(status);
            updateById(conn);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearTokens(Long connectionId) {
        // update-strategy=not_null のため、null化はUpdateWrapperで明示する。
        // tokenVersionを進めて、解除前に読んだtoken snapshotでの送信・refresh競合を断つ。
        IntegrationConnection current = getById(connectionId);
        if (current == null) {
            return;
        }
        int nextVersion = (current.getTokenVersion() == null ? 1 : current.getTokenVersion()) + 1;
        update(new LambdaUpdateWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getId, connectionId)
                .set(IntegrationConnection::getEncryptedTokens, null)
                .set(IntegrationConnection::getExpiresAt, null)
                .set(IntegrationConnection::getConnectedBy, null)
                .set(IntegrationConnection::getConnectedAt, null)
                .set(IntegrationConnection::getLastRefreshedAt, null)
                .set(IntegrationConnection::getRefreshLeaseToken, null)
                .set(IntegrationConnection::getRefreshLeaseExpiresAt, null)
                .set(IntegrationConnection::getSendSuspendedUntil, null)
                .set(IntegrationConnection::getSendSuspensionKind, null)
                .set(IntegrationConnection::getTokenVersion, nextVersion)
                .set(IntegrationConnection::getStatus, "DISCONNECTED"));
    }

    @Override
    public String registerForbidden(Long connectionId, boolean write) {
        IntegrationConnection conn = getById(connectionId);
        if (conn == null) {
            return FORBIDDEN_CONFIRMED;
        }
        LocalDateTime now = LocalDateTime.now();
        String kind = conn.getSendSuspensionKind();
        // 読み取りの403の印と書き込みの403の印を分ける。書き込みの印は読み取りの
        // 成功では消えないため、送信前のGETが成功しても待機後の送信403で確定できる。
        String suspectKind = write ? "FORBIDDEN_SUSPECT_WRITE" : "FORBIDDEN_SUSPECT";
        if ("FORBIDDEN_CONFIRMED".equals(kind) || "FORBIDDEN_CONFIRMED_WRITE".equals(kind)) {
            // 既に権限不足と確定している。反対側の403で印を上書きしない
            // （書き込み確定を読み取り確定へ落とすとGET成功で消え、送信403が
            // 再び初回扱いになって確定が遅れるため）。429で延ばされていた期限だけ戻す。
            if (conn.getSendSuspendedUntil() != null) {
                baseMapper.suspendSending(connectionId, kind, null, now);
            }
            return FORBIDDEN_CONFIRMED;
        }
        if ("FORBIDDEN_SUSPECT".equals(kind) || "FORBIDDEN_SUSPECT_WRITE".equals(kind)) {
            if (conn.getSendSuspendedUntil() != null && conn.getSendSuspendedUntil().isAfter(now)) {
                // 既に抑制中（並行するジョブも403を受けた）。期限は延ばさない。
                // ただし書き込みの403は読み取りの印を書き込みの印へ上げる
                // （読み取りの成功で消えて、確定が1回分遅れるのを防ぐ）。
                if (write && "FORBIDDEN_SUSPECT".equals(kind)) {
                    baseMapper.suspendSending(connectionId, suspectKind,
                            conn.getSendSuspendedUntil(), now);
                }
                return FORBIDDEN_SUSPECTED;
            }
            if (conn.getSendSuspendedUntil() != null
                    && conn.getSendSuspendedUntil()
                            .plusSeconds(FORBIDDEN_SUSPECT_STALE_SECONDS - FORBIDDEN_SUSPEND_SECONDS)
                            .isBefore(now)) {
                // 印を付けてから1時間を超えている。約10分の待機直後の試行ではないため、
                // 前回の403と結び付けて権限誤りと確定せず、初回の403として扱い直す。
                baseMapper.suspendSending(connectionId, suspectKind,
                        now.plusSeconds(FORBIDDEN_SUSPEND_SECONDS), now);
                log.warn("freee会計の403の印が古いため初回として扱い、送信を{}秒止めます: connectionId={}",
                        FORBIDDEN_SUSPEND_SECONDS, connectionId);
                return FORBIDDEN_SUSPECTED;
            }
            // 約10分待った後の試行でも403。権限・プラン誤りと確定する。
            // 確定の印も読み取りと書き込みを分ける。書き込みの疑いの印が付いていた
            // 接続で読み取りが403になっても、書き込み確定へ寄せて印を落とさない
            // （読み取り確定にするとGET成功で消え、書き込みの印まで失われるため）。
            String confirmedKind = write || "FORBIDDEN_SUSPECT_WRITE".equals(kind)
                    ? "FORBIDDEN_CONFIRMED_WRITE" : "FORBIDDEN_CONFIRMED";
            baseMapper.suspendSending(connectionId, confirmedKind, null, now);
            log.warn("freee会計の403が待機後も続くため権限・プラン誤りと確定します: connectionId={}", connectionId);
            return FORBIDDEN_CONFIRMED;
        }
        baseMapper.suspendSending(connectionId, suspectKind,
                now.plusSeconds(FORBIDDEN_SUSPEND_SECONDS), now);
        log.warn("freee会計の403を利用制限の可能性として送信を{}秒止めます: connectionId={}",
                FORBIDDEN_SUSPEND_SECONDS, connectionId);
        return FORBIDDEN_SUSPECTED;
    }

    @Override
    public void registerForbiddenConfirmed(Long connectionId, boolean write) {
        IntegrationConnection conn = connectionId == null ? null : getById(connectionId);
        if (conn == null) {
            return;
        }
        // 確定の印も読み取りと書き込みを分ける。書き込みの印（疑い・確定）が既に
        // ある接続で読み取りの権限不足が確定しても、読み取り確定へ落とさない
        // （GET成功で書き込みの印まで消えてしまうため）。
        String kind = conn.getSendSuspensionKind();
        String confirmedKind = write || "FORBIDDEN_SUSPECT_WRITE".equals(kind)
                || "FORBIDDEN_CONFIRMED_WRITE".equals(kind)
                ? "FORBIDDEN_CONFIRMED_WRITE" : "FORBIDDEN_CONFIRMED";
        baseMapper.suspendSending(connectionId, confirmedKind, null, LocalDateTime.now());
    }

    @Override
    public void clearForbiddenSuspect(Long connectionId, boolean write) {
        if (connectionId == null) {
            return;
        }
        try {
            // 読み取りの成功では読み取りの印（疑い・確定）だけを消す。書き込みの印は
            // 書き込みの成功でだけ消す（読み取りの権限があっても書き込みの権限が
            // 無いことがある）。書き込みの成功でも読み取りの確定は消さない。
            if (write) {
                baseMapper.clearWriteForbiddenSending(connectionId, LocalDateTime.now());
            } else {
                baseMapper.clearReadForbiddenSending(connectionId, LocalDateTime.now());
            }
        } catch (Exception e) {
            // 取得・送信自体は成功している。印の解除失敗で成功を失敗に変えない
            // （次の成功で解除し直す。古い印は1時間超で初回扱いになる）。
            log.warn("freee会計の403の印の解除に失敗しました: connectionId={} error_type={}",
                    connectionId, e.getClass().getSimpleName());
        }
    }

    @Override
    public LocalDateTime sendSuspendedUntil(Long connectionId) {
        IntegrationConnection conn = connectionId == null ? null : getById(connectionId);
        if (conn == null || conn.getSendSuspendedUntil() == null
                || !conn.getSendSuspendedUntil().isAfter(LocalDateTime.now())) {
            return null;
        }
        return conn.getSendSuspendedUntil();
    }

    @Override
    public void registerRateLimited(Long connectionId, int retryAfterSeconds) {
        IntegrationConnection conn = getById(connectionId);
        if (conn == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        int waitSeconds = Math.max(1, Math.min(retryAfterSeconds, 86_400));
        LocalDateTime until = now.plusSeconds(waitSeconds);
        if (conn.getSendSuspendedUntil() != null && conn.getSendSuspendedUntil().isAfter(until)) {
            return; // 既により長い抑制がかかっている
        }
        // 権限確定・書き込みの印は429で上書きしない。RATE_LIMITEDに変わると
        // 読み取りの成功等で印が消え、送信403が再び「初めての403」になって
        // 権限確定が遅れるため、印は残して期限だけRetry-Afterまで延ばす。
        String kind = conn.getSendSuspensionKind();
        String suspensionKind = "FORBIDDEN_CONFIRMED".equals(kind)
                || "FORBIDDEN_CONFIRMED_WRITE".equals(kind)
                || "FORBIDDEN_SUSPECT_WRITE".equals(kind) ? kind : "RATE_LIMITED";
        baseMapper.suspendSending(connectionId, suspensionKind, until, now);
        log.warn("freee会計の429で接続の送信を{}秒止めます: connectionId={}", waitSeconds, connectionId);
    }

    /** 日次上限（事業所とアプリごとに1日3,000回。プランで違うため設定にする。#1716）。 */
    @Value("${freee.accounting.daily-api-limit:3000}")
    private int dailyApiLimit = 3000;

    /** 日次上限の何割を超えたら管理者へ知らせるか（#1716）。 */
    @Value("${freee.accounting.daily-api-limit-alert-ratio:0.8}")
    private double dailyApiLimitAlertRatio = 0.8;

    /** 管理者通知の発行経路（任意注入。未配線の環境ではログだけ残す。#1716）。 */
    private com.ses.service.notification.NotificationFallbackPublisher notificationPublisher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotificationPublisher(
            com.ses.service.notification.NotificationFallbackPublisher notificationPublisher) {
        this.notificationPublisher = notificationPublisher;
    }

    @Override
    public void recordApiCall(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"));
        try {
            if (baseMapper.incrementApiCallCount(connectionId, today, LocalDateTime.now()) == 0) {
                return;
            }
            IntegrationConnection conn = getById(connectionId);
            if (conn == null || !today.equals(conn.getApiCallDate())
                    || conn.getApiCallCount() == null || dailyApiLimit <= 0) {
                return;
            }
            int threshold = (int) Math.ceil(dailyApiLimit * dailyApiLimitAlertRatio);
            if (conn.getApiCallCount() < threshold
                    || today.equals(conn.getApiDailyLimitAlertedDate())) {
                return;
            }
            if (baseMapper.markDailyLimitAlerted(connectionId, today, LocalDateTime.now()) == 0) {
                return; // 他ノードが先に通知した
            }
            log.warn("freee会計APIの当日の呼び出し回数が上限に近づいています: connectionId={} count={} limit={}",
                    connectionId, conn.getApiCallCount(), dailyApiLimit);
            if (notificationPublisher != null) {
                String tenantId = conn.getTenantId() != null ? conn.getTenantId() : "default";
                com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant(tenantId, () ->
                        notificationPublisher.publishToUserOrAdmins(null, "FREEE_DAILY_API_LIMIT",
                                com.ses.service.notification.NotificationMessageText.keyForm(
                                        "accounting.freeeDailyLimit.notification.title"),
                                com.ses.service.notification.NotificationMessageText.keyForm(
                                        "accounting.freeeDailyLimit.notification.message",
                                        conn.getApiCallCount(), dailyApiLimit),
                                com.ses.common.constant.NotificationLinks.ACCOUNTING_INTEGRATION,
                                "freee-daily-api-limit-" + connectionId + "-" + today,
                                "accounting-integration"));
            }
        } catch (Exception e) {
            // 回数の記録・通知の失敗で本来のAPI呼び出しを止めない
            log.warn("freee会計APIの呼び出し回数の記録に失敗しました: connectionId={} error_type={}",
                    connectionId, e.getClass().getSimpleName());
        }
    }

    @Override
    public List<IntegrationConnection> listConnections(String tenantId) {
        List<IntegrationConnection> list = list(new LambdaQueryWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getTenantId, tenantId != null ? tenantId : "default")
                .orderByAsc(IntegrationConnection::getId));

        for (IntegrationConnection c : list) {
            c.setEncryptedTokens(null); // セキュリティのためマスク
        }
        return list;
    }

    @Override
    public List<IntegrationConnection> listConnectionsByLegalEntities(String tenantId, java.util.Set<Long> allowedLegalEntityIds) {
        List<IntegrationConnection> list = list(new LambdaQueryWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getTenantId, tenantId != null ? tenantId : "default")
                .and(w -> w.isNull(IntegrationConnection::getLegalEntityId)
                        .or().in(IntegrationConnection::getLegalEntityId, allowedLegalEntityIds))
                .orderByAsc(IntegrationConnection::getId));

        for (IntegrationConnection c : list) {
            c.setEncryptedTokens(null); // セキュリティのためマスク
        }
        return list;
    }

    @Override
    public IntegrationConnection getByIdScoped(Long connectionId, String tenantId, java.util.Set<Long> allowedLegalEntityIds) {
        String effectiveTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId : "default";
        // R1-P1-06: tenant と法人条件を SQL (LambdaQueryWrapper) で同時適用する (Java 側判定は行わない)
        if (allowedLegalEntityIds == null) {
            return getOne(new LambdaQueryWrapper<IntegrationConnection>()
                    .eq(IntegrationConnection::getId, connectionId)
                    .eq(IntegrationConnection::getTenantId, effectiveTenant));
        }
        if (allowedLegalEntityIds.isEmpty()) {
            return null;
        }
        return getOne(new LambdaQueryWrapper<IntegrationConnection>()
                .eq(IntegrationConnection::getId, connectionId)
                .eq(IntegrationConnection::getTenantId, effectiveTenant)
                .and(w -> w.isNull(IntegrationConnection::getLegalEntityId)
                        .or().in(IntegrationConnection::getLegalEntityId, allowedLegalEntityIds)));
    }

    // === AES-256 GCM 暗号化 / 復号 ===

    private String encrypt(String plainText) throws Exception {
        if (encryptionKey == null || encryptionKey.isBlank()) {
            throw new IllegalStateException(
                    "freee.accounting.token-encryption-key（会計接続の暗号鍵）が空のため暗号化しません");
        }
        byte[] keyBytes = Arrays.copyOf(encryptionKey.getBytes(StandardCharsets.UTF_8), 32);
        SecretKeySpec keySpec = new SecretKeySpec(keyBytes, "AES");

        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(128, iv));
        byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

        byte[] combined = new byte[iv.length + cipherText.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);

        return Base64.getUrlEncoder().withoutPadding().encodeToString(combined);
    }

    private String decrypt(String cipherTextBase64) throws Exception {
        byte[] combined = Base64.getUrlDecoder().decode(cipherTextBase64);
        if (combined.length < 12) {
            throw new IllegalArgumentException("Invalid ciphertext length");
        }

        byte[] iv = Arrays.copyOfRange(combined, 0, 12);
        byte[] cipherText = Arrays.copyOfRange(combined, 12, combined.length);

        byte[] keyBytes = Arrays.copyOf(encryptionKey.getBytes(StandardCharsets.UTF_8), 32);
        SecretKeySpec keySpec = new SecretKeySpec(keyBytes, "AES");

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, iv));
        byte[] plain = cipher.doFinal(cipherText);

        return new String(plain, StandardCharsets.UTF_8);
    }
}
