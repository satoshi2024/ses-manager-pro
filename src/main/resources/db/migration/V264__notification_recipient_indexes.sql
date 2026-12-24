-- #1248: お知らせ未読件数・一覧が t_notification 全件読みになる問題への索引。
-- 可視条件は「本人宛（recipient_user_id = 本人）」と「全員宛（recipient_user_id IS NULL）」の
-- 2枝に分解済み（NotificationMapper）。各枝を tenant + 宛先で引けるようにする。
-- 本人宛枝: tenant_id + recipient_user_id + created_at（一覧の新しい順にも効く）。
CREATE INDEX idx_notification_tenant_recipient_created
    ON t_notification (tenant_id, recipient_user_id, created_at);
-- 全員宛枝: menu_key の IN 集合でも絞れるよう menu_key を挟む。
CREATE INDEX idx_notification_tenant_recipient_menu_created
    ON t_notification (tenant_id, recipient_user_id, menu_key, created_at);
