-- permission-group-seed-h2.sql の後片付け（#1609）。
-- seed は commit するテスト（@Transactional なし）で流すと共有 H2 に残り、利用者 9001 = 営業 などの割当が
-- 後のテストの権限判定を変える。seed の前はどの表も空なので、空に戻す。
DELETE FROM t_permission_group_action;
DELETE FROM t_user_permission_group;
DELETE FROM m_permission_group;
