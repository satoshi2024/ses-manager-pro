-- V223: 画面「機能の開放」（feature-enablement-console。V203・V204・V211）を撤去したあとの後始末
-- 機能の開閉は設定ファイルの機能スイッチ（app.features.*・privacy.retention.enabled。既定は全てON）へ戻した。
-- 画面の menu（V203）と、その role の割当てを消す。管理者以外の group には feature-enablement.* の action を seed していない（V203）。
-- t_feature_enablement_* の表と既存の行（開放状態・設定・追記専用の履歴）は残す（適用済み migration と監査の参照を壊さないため。
-- DROP は別の判断とする）。application はもうこれらの表を読まない。

DELETE FROM t_role_menu
WHERE menu_id IN (
    SELECT id FROM (SELECT id FROM m_menu WHERE menu_key = 'feature-enablement') x
);

DELETE FROM t_permission_group_action
WHERE action_key LIKE 'feature-enablement.%';

DELETE FROM m_menu WHERE menu_key = 'feature-enablement';
