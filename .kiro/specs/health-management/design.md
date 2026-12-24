# 健康管理 設計

- 表: `m_labor_workplace`、`t_health_worker`、`t_health_policy`、`t_health_retention_setting`、`t_health_access_log`（V271）、`m_health_checkup_item`、`t_health_checkup`、`t_health_checkup_item`、`t_health_checkup_report`（V272）、`t_doctor_interview`（V273）、`t_stress_check_round`、`t_stress_check_target`、`t_stress_check_group_analysis`、`t_stress_check_group_viewer`（V274）。
- 権限resource: `health-worker`、`health-check`、`doctor-interview`、`stress-check`。`AuthorizationServiceImpl` が管理者短絡・HR自動許可・`*`・break-glass を健康actionでは全て拒否し、明示割当だけを許可する。
- API: `/api/health-workers`、`/api/health-checks`、`/api/doctor-interviews`、`/api/stress-checks`、`/api/profile/health`。画面: `/health`、`/health/checkups`、`/health/doctor-interviews`、`/health/stress-checks`、`/profile/health`。
- 純粋な判定（対象判定・省略年齢・期限・長時間の式・義務区分・集団分析10人）は `HealthRules` に置き単体テストする。長時間の式は分単位で `workedMinutes*7 - days*2400 > 4800*7` とし、途中で丸めない。既存の36協定の警告とは別計算で、`t_overtime_followup.health_action_status` は使わない。
- CSV取込（健診・ストレス）は全行検証してから書く。未知の列（数値・点数・判定を含む）があれば全体を拒否し、ファイルも内容も保存・logしない。
- 文書は `DocumentService` 経由で登録し、健康の文書種別は台帳から常に除外、汎用取得は全員拒否。開けるのは健康管理APIと本人画面だけ。
- 通知は内容なし（「健康管理のお知らせがあります」だけ）。日次schedulerが期限・未了を担当者と本人へ知らせる。
- JOIN起票時は担当者へ内容なし通知し、JOINテンプレートに雇入時健診の手配タスクを入れる（結果は書かない）。
