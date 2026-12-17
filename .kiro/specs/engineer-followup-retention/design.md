# Design — 要員フォロー・定着リスク管理（FR-11）

## 退社済み要員と外部アカウントの扱い（2026-12-17。#697）

入社・退社は system の中の変更だけで行い、外部のアカウント（外部 provider）とは接続しない。本番は `external-account.provider: none` のままとし、退社の完了では外部アカウントを「手動確認待ち」（`REVOKE_MANUAL_PENDING`）として登録するだけで送信・再試行・警報を繰り返さない。担当者が外部のサービスで手で止めた後、外部アカウント画面または `POST /api/external-accounts/{id}/confirm-revoke` で確認結果を記録する。

退社しても data は削除しない。要員は `status`（`Bench` 等）を変えず、`t_engineer.resigned_at` に退社基準日（anchorDate）が入る（V224。復職・入社の完了でNULLへ戻る）。退社済みの要員は既定で要員一覧・検索・マッチング・KPI・離職リスク・通知・一括操作から外れる。管理者・人事は要員一覧の「退社済みを表示」（`includeResigned`）で退社済みの要員と過去の記録（契約・精算・資格・手続きの案件）を見られる。紐付けの解除では記録を消さず履歴表 `t_engineer_account_link_history` へ移し、復職で同じ要員を再び紐付けられる。

親: ロードマップ FR-11。再利用: `EngineerSales`（担当営業）・`Engineer`（status=Bench）・`Contract`（Bench期間導出）・`NotificationService`・`DataScopeService`・要員詳細画面。

## 1. DDL（`db/migration/V4x__engineer_followup.sql`）

```sql
CREATE TABLE t_engineer_followup (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id   BIGINT NOT NULL,
  followup_type VARCHAR(20) NOT NULL COMMENT '1on1/面談/連絡',
  followup_date DATE NOT NULL,
  satisfaction  TINYINT NULL COMMENT '満足度 1-5',
  topic         VARCHAR(200) NULL,
  content       TEXT NULL,
  next_date     DATE NULL COMMENT '次回フォロー予定',
  created_by    BIGINT NULL,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  INDEX idx_ef_engineer (engineer_id),
  INDEX idx_ef_next (next_date),
  CONSTRAINT fk_ef_engineer FOREIGN KEY (engineer_id) REFERENCES t_engineer(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='要員フォロー記録';
-- メニュー不要（要員詳細内。api_prefix は engineer 配下 /api/engineers/{id}/followups を流用）
```
> テストDB二重維持（`engineer-schema-h2.sql`／`application-test.yml`／`FlywayMigrationSmokeTest`）。

## 2. バックエンド

- `entity/EngineerFollowup` / `mapper` / `service`。
- API `/api/engineers/{engineerId}/followups`（CRUD、`DataScopeService.assertAllowedEngineer`。IDOR防止は `EngineerCareerApiController` の `findOwnedOrThrow` 方式を踏襲）。
- 定着リスク `RetentionRiskService.score(engineerId)`:
  - Bench期間（`Engineer.status=Bench` の継続日数 or 直近契約 endDate からの経過）＋ 直近満足度（低いほど加点）＋ フォロー間隔超過（最終フォローからの日数）を合成した簡易スコア。閾値は `m_system_config`。
- 通知: 日次スケジューラで `next_date < 今日` の未実施フォローを担当営業（`EngineerSales` 主担当）へ `NotificationService`（dedupe キー=engineer×next_date）。

## 3. フロント
- 要員詳細に「フォロー履歴」カード（登録モーダル・履歴リスト・次回期日）。要員一覧に定着リスクバッジ/フィルタ。
- `SES.escapeHtml`／`SES.toast.*`／SweetAlert2 規約遵守。

## 4. テスト
- `EngineerFollowupServiceTest`（CRUD・スコープ・IDOR）。
- `RetentionRiskServiceTest`（Bench長期/低満足度/間隔超過で高スコア、閾値）。
- 期日超過通知の生成・dedupe。
</content>
