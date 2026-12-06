-- ============================================================
-- V211: 機能の開放の署名の基盤を撤去する（ENT-FE-C4）
--
-- 署名（t_feature_sign_off*）と申請（t_feature_enablement_request）は、どの機能を開く条件にも、どの操作にも使われなくなった。5表と、
-- 署名の組の member・延長の記録を追記専用にしていた trigger 4件を消す。署名者の氏名・元の file 名を持つ列も表ごと無くなる。
--   - 残す表: 世代（t_feature_enablement_generation）・開放状態（_state）・設定（_setting）・履歴（_event）。履歴の trigger 2件も残す。
--   - trigger の総数は 73 → 69（deploy-runbook §1.2・§3.4）。
--   - 開放状態に、開いている NF05（外部システムとの接続）は開いた時の接続の内容の指紋（値と正規形の版の両方）を持つという CHECK を足す。
--     指紋の無いまま開いている行は、先に閉じて履歴に残す。
--
-- 規則:
--   - lock の順は application と同じ（世代の行 → 開放状態）。世代・履歴・開放状態の書込みは最初の DDL の前に終える（MySQL の DDL は暗黙に
--     commit する）。NF05 outbound を閉じた時の送信の停止の記録は、次の起動の IntegrationHubOutboundStartupBarrier が書く（V204 と同じ）。
--   - trigger は名前を書いて先に消し、表は FK の子から親の順に消す（FK に参照動作を付けない。IF EXISTS を付けない。既に無い schema なら
--     止まり、想定と違う DB で進めない）。
--   - 署名の文書の実体（upload root の file）は SQL では消せず、古い metadata の行（t_file_security_metadata.file_kind =
--     'FEATURE_SIGN_OFF'）にも触れない。行が残る DB では、汎用の取得と再検査を種別の名前で拒み（FileStorageServiceImpl）、孤児の清掃は
--     行のある実体を飛ばす（行を論理削除すると、猶予を過ぎたものから消える）。新規導入ではどちらも無い。
--   - data element の catalog の2行（FEATURE_SIGN_OFF_SIGNER_NAME・FEATURE_SIGN_OFF_DOCUMENT）は消す。ただし、その element の保全（hold）が
--     有効な tenant と、保全の記録の書込みが途中の tenant（pending）では残す（保全の対象を catalog から消さない。残した間は孤児の清掃が
--     保存名を解決できずに止まり、実体を消さない）。
--   - 新規導入では5表とも空で、開放状態の行も無いため、どの DML も業務の行を書かない（catalog の2行だけを消す）。
-- 規約（決定XB-6）: V203・V204 へ書き戻さない。H2 の schema-feature-enablement-h2.sql と engineer-schema-h2.sql は V203・V204・本 migration を
-- 重ねた結果の定義を持ち、FeatureEnablementSchemaContractTest が一致を固定する。
-- ============================================================

-- 1. 指紋の無いまま開いている NF05 を閉じる（世代を1つ上げ、履歴へ残してから、開放状態を変える）
INSERT INTO t_feature_enablement_generation (tenant_id, generation, updated_at)
SELECT DISTINCT s.tenant_id, 1, NOW(6)
FROM t_feature_enablement_state s
WHERE s.feature_key IN ('NF05_INBOUND', 'NF05_OUTBOUND') AND s.state IN ('OPEN', 'OPEN_PENDING_RESTART')
  AND (s.config_fingerprint IS NULL OR s.config_fingerprint_format IS NULL)
ON DUPLICATE KEY UPDATE generation = t_feature_enablement_generation.generation + 1, updated_at = NOW(6);

INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, subject_id, event_type, from_state, to_state,
                                        reason_code, condition_summary, actor_type, actor_user_id, correlation_id,
                                        generation, occurred_at)
SELECT s.tenant_id, 'FEATURE', s.feature_key, s.id, 'AUTO_CLOSED', s.state, 'AUTO_CLOSED',
       CASE s.feature_key WHEN 'NF05_INBOUND' THEN 'nf05.inbound.configFingerprint.missing'
                          ELSE 'nf05.outbound.configFingerprint.missing' END,
       NULL, 'SYSTEM', NULL, NULL, g.generation, NOW(6)
FROM t_feature_enablement_state s
JOIN t_feature_enablement_generation g ON g.tenant_id = s.tenant_id
WHERE s.feature_key IN ('NF05_INBOUND', 'NF05_OUTBOUND') AND s.state IN ('OPEN', 'OPEN_PENDING_RESTART')
  AND (s.config_fingerprint IS NULL OR s.config_fingerprint_format IS NULL)
ORDER BY s.id;

UPDATE t_feature_enablement_state
SET closed_reason = CASE feature_key WHEN 'NF05_INBOUND' THEN 'nf05.inbound.configFingerprint.missing'
                                     ELSE 'nf05.outbound.configFingerprint.missing' END,
    closed_by = NULL, closed_at = NOW(6), unverifiable_since = NULL, unverifiable_reason = NULL,
    version = version + 1, updated_at = NOW(6), state = 'AUTO_CLOSED'
WHERE feature_key IN ('NF05_INBOUND', 'NF05_OUTBOUND') AND state IN ('OPEN', 'OPEN_PENDING_RESTART')
  AND (config_fingerprint IS NULL OR config_fingerprint_format IS NULL);

-- 2. data element の catalog の2行（保全が有効・途中の tenant では残す）
DELETE FROM m_pii_data_element
WHERE data_element_id IN ('FEATURE_SIGN_OFF_SIGNER_NAME', 'FEATURE_SIGN_OFF_DOCUMENT')
  AND NOT EXISTS (SELECT 1 FROM t_legal_hold h
                  WHERE h.tenant_id = m_pii_data_element.tenant_id
                    AND h.data_element_id = m_pii_data_element.data_element_id
                    AND h.status = 'ACTIVE')
  AND NOT EXISTS (SELECT 1 FROM t_privacy_projection_state p
                  WHERE p.tenant_id = m_pii_data_element.tenant_id
                    AND p.pending_command_id IS NOT NULL);

-- 3. 追記専用の trigger 4件
DROP TRIGGER trg_fe_bundle_member_no_update;
DROP TRIGGER trg_fe_bundle_member_no_delete;
DROP TRIGGER trg_fe_extension_no_update;
DROP TRIGGER trg_fe_extension_no_delete;

-- 4. 署名と申請の5表（FK の子から親の順）
DROP TABLE t_feature_sign_off_bundle_member;
DROP TABLE t_feature_sign_off_bundle;
DROP TABLE t_feature_sign_off_extension;
DROP TABLE t_feature_sign_off;
DROP TABLE t_feature_enablement_request;

-- 5. 開いている NF05 は、開いた時の接続の内容の指紋を持つ
ALTER TABLE t_feature_enablement_state
    ADD CONSTRAINT ck_fe_state_fingerprint CHECK (feature_key NOT IN ('NF05_INBOUND', 'NF05_OUTBOUND')
        OR state NOT IN ('OPEN', 'OPEN_PENDING_RESTART')
        OR (config_fingerprint IS NOT NULL AND config_fingerprint_format IS NOT NULL));
