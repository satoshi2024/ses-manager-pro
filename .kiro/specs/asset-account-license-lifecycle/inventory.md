# Inventory & DG-09 決定台帳 — `asset-account-license-lifecycle` (NF-09)

## 1. 現行システム資産・依存関係のインベントリ

| 領域 / エンティティ | 既存テーブル / サービス | 本機能（NF-09）との関係 | 留意事項 |
|---|---|---|---|
| **要員マスタ** | `t_engineer`, `EngineerService` | 貸与先 (`assignee_type = 'ENGINEER'`, `assignee_id = engineer.id`) | 退社ステータス (`status = '退社'`) との整合性確認 |
| **内部ユーザー** | `sys_user`, `SysUserService` | 貸与先 (`assignee_type = 'USER'`, `assignee_id = sys_user.id`) | ユーザー無効化 (`status = 0`) 時の資産・アカウント確認 |
| **法人・組織** | `m_organization_unit` | 資産所有法人 (`owner_company_id` = `legal_entity_id`), 費用負担組織 (`cost_center_id`) | 法人別資産集計、組織別ライセンス費用配賦 |
| **法定文書・証跡** | `t_document`, `DocumentService` | 受渡し・返却時の受領書・誓約書 (`handover_evidence_doc_id`, `return_evidence_doc_id`) | `DocumentLink` 構造に準拠、独自ファイル保存カラムを作らない |
| **紛失インシデント** | `t_asset_lost_incident`, `AssetLostIncidentService` | LOST資産の起票・リモートワイプ・警察届・保険申請・関連証跡 | V133で資産ごとに1行。秘密情報は保存せず、`ASSET_LOST_INCIDENT` DocumentLinkと通知outboxを利用 |
| **退社ワークフロー** | `engineer-lifecycle-workflow` (NF-01) | 退社ゲートでの未返却資産・未失効アカウント・未解放ライセンス blocker 検査 | `RESIGN_ASSET_RETURN` の状態に加え、`AssetOffboardingService` の3 blocker実照合を正本とする |
| **内部統制・承認** | `ApprovalEngineService` | 資産未返却・アカウント未失効・ライセンス未解放のまま退社させる場合の例外承認 | `RequestType = LIFECYCLE_EXCEPTION`、対象一致、承認済みstatus、対象要員・退社case・`RESIGN_ASSET_RETURN` taskの完全一致、Approval Actionの実操作ユーザーを`approved_by`へ保存、`t_asset_offboarding_waiver` 永続台帳 |
| **通知基盤** | `NotificationService`, `t_notification_outbox` | 返却期日接近・超過、棚卸し、失効未確認のアラート通知 | Deduplication Key による重複抑止 |

---

## 2. DG-09 決定台帳 (Decision Gate 09)

### 2.1 資産種別・所有法人・棚卸し頻度
- **資産種別 (`category`)**:
  - `PC`: ノートPC、デスクトップPC
  - `MONITOR`: 外部ディスプレイ
  - `SMARTPHONE`: 検証用・業務貸与スマートフォン
  - `TABLET`: タブレット端末
  - `SECURITY_KEY`: FIDO2/Passkey ハードウェアトークン
  - `OTHER`: ポケットWi-Fi、周辺機器、その他
- **所有法人 (`owner_company_id`)**:
  - `m_company` は存在しないため新設せず、`m_organization_unit.legal_entity_id` と同値の法人スコープ値を保持する。NULLの場合は「全社共通（自社保有）」として扱うが、空の許可集合を全件公開に使わない。
- **棚卸し頻度**:
  - 定期棚卸しは **半期に1回（年2回: 3月末・9月末基準日）** を標準とし、任意タイミングでの臨時棚卸しも実施可能とする。
- **資産ステータス**: `IN_STOCK`（保管中）、`ASSIGNED`（貸与中）、`UNDER_MAINTENANCE`（修理/保守中）、`LOST`（紛失）、`DISPOSED`（廃棄済）、`RESERVED`（予約済）の6値に固定する。

### 2.2 外部MDM/IdP連携と正本性
- **正本（Source of Truth）**:
  - 物理資産の貸与状態およびアカウントの付与方針は **本システム（SES Manager Pro）が正本**。
  - 実際の認証認可・SSOセッションは **外部IdP（Microsoft Entra ID 等）が正本**。
  - 端末の遠隔制御・暗号化状態は **外部MDM（Microsoft Intune 等）が正本**。
- **連携範囲**:
  - 初版では外部システムとの直接同期は Mock Adapter / Webhook / 手動失効確認を基本とし、外部連携（NF-05）は PR #695 で撤去した（2026-12-16）ため、自動プロビジョニング/デプロビジョニングへの拡張は行わない。
  - 外部呼出しのタイムアウトやエラー時は失効完了とみなさない **Fail-Closed 原則** を徹底する。
  - 同一失効keyのclaimはMySQLのatomic updateで1回に限定し、confirmation例外はaccount単位でretry状態を保存してpollを継続する。

### 2.3 紛失・事故インシデント運用
- 資産紛失発生時は `AssetService.reportLost` の専用経路でステータスを `LOST` に更新し、V133の `t_asset_lost_incident` へ以下を記録する:
  - インシデント起票日時・報告者・紛失状況/初動メモ
  - 外部MDMを通じたリモートワイプ要求・実施・確認状態と各日時
  - 警察届出番号（遺失届受領番号）
  - 保険申請状態/日時および保険求償証拠書類（始末書、届出受理証明書スキャン等の `t_document` リンク）
- 対応更新は `GET/PUT /api/assets/{assetId}/lost-incident` で行い、`t_document_link.target_type = ASSET_LOST_INCIDENT` として関連文書を追加する。LOST遷移・台帳起票・関係者への緊急通知outbox登録は同一transactionで行う。

---

## 3. 秘密非保存 (No Secrets Stored) 対象外インベントリ

本システムは以下の秘密情報を **一切保存・受領・ログ出力しない**:
- 外部アカウントのパスワード（平文・暗号化問わず）
- APIトークン / アクセストークン / リフレッシュトークン
- OAuth Client Secret / プライベートキー
- 2要素認証リカバリーコード / バックアップコード
- クレジットカード番号 / 銀行口座暗証番号

※ パスワード管理や認証情報配布は 1Password, Bitwarden 等の専用秘密情報管理ツールまたは SSO IdP のセルフサービスパスワードリセットに委ねる。

---

## 4. V182 マイグレーション・修復計画ドキュメント索引 (V182 Migration & Repair Plan Index)

| ドキュメント名 | 概要・対象範囲 | ステータス |
|---|---|---|
| `v182-rehearsal-contract.md` | V182 リハーサル検証契約書（特定コミット `27a000f2225f272fe2c3b5094de6325c7714dd41`、使い捨て tmpfs MySQL 上の 5 リハーサルシナリオ、証跡 `.kiro/evidence/20261026-v182-rehearsal/`。現 HEAD への昇格や本番承認ではない限定合格事実） | **REHEARSAL FACT PASS（特定コミットリハーサル合格・現HEAD/本番未承認）** |
| `v182-production-runbook-draft.md` | V182 本番マイグレーションおよびデータ修復 実行運用手順書（Runbook Draft、境界 A/B/C 手順草案） | **PLAN PASS（限定文書レビュー通過・本番運用決裁PENDING）** |
| `v182-repair-executor-boundary-a-plan.md` | V182 修復エグゼキュータ 境界 A（電子インボイス集約）最小実装計画書（限定計画承認済・第一切片是正版：全50テスト・TEST NOT RUN） | **PLAN PASS（限定計画承認済・第一切片是正提出・TEST NOT RUN）** |
