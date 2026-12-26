-- ============================================================
-- V277: 健康管理の指名groupから不要な privacy.* の拒否行を外す（#1482）
-- health-officer / stress-check-operator は全体 baseline '*' を持たないため、
-- ProductionSecurityConfigurationValidator の privacy deny 不変条件の対象外であり、
-- AuthorizationServiceImpl でも '*' は privacy.* の許可根拠にならない。
-- 拒否行があると、role-admin / privacy-admin を持つ管理者が健康担当を兼務した際に
-- 拒否が許可を上書きし、/privacy/holds 等が 403 になっていた。
-- 削除しても非管理者や健康担当単独の管理者には privacy.* は開かない。
-- ============================================================

DELETE FROM t_permission_group_action
WHERE action_key = 'privacy.*'
  AND deny_flag = 1
  AND group_id IN (
    SELECT g.id
    FROM m_permission_group g
    WHERE g.group_key IN ('health-officer', 'stress-check-operator')
      AND NOT EXISTS (
        SELECT 1
        FROM (SELECT group_id, tenant_id FROM t_permission_group_action
              WHERE action_key = '*' AND deny_flag = 0 AND deleted_flag = 0) w
        WHERE w.group_id = g.id AND w.tenant_id = g.tenant_id
      )
  );
