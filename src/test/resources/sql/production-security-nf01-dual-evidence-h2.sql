-- prod の完全な context（ProductionSecurityConfigurationTest）で、NF01 二者確認が設定スイッチで ON（既定）のまま、
-- 証跡種別が許可値の外の行（小文字の dual_confirmation）がテンプレートにある状態から起動する（起動は止めない。
-- 画面「機能の開放」の撤去の後は、公開前の手動確認で見つける）。値は全て合成。class 専用の H2 へ context の初期化で1回だけ
-- 投入する（冪等）。
INSERT INTO m_lifecycle_template (template_type, name, version_no, status, valid_from)
SELECT 'FE-PROD-SEED', 'FE-B01 の起動の試験', 1, 'INACTIVE', DATE '2026-11-01'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM m_lifecycle_template WHERE template_type = 'FE-PROD-SEED');

INSERT INTO m_lifecycle_template_task (template_id, task_code, task_name, assignee_rule, evidence_type)
SELECT t.id, 'DUAL1', '二者確認', 'ROLE', 'dual_confirmation'
FROM m_lifecycle_template t
WHERE t.template_type = 'FE-PROD-SEED'
  AND NOT EXISTS (SELECT 1 FROM m_lifecycle_template_task k WHERE k.template_id = t.id);
