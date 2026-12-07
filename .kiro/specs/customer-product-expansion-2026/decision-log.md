# 実装前Decision Log

後続AIは未決事項を黙って決めてはならない。`blocking=yes` の項目が未確定なら、該当specの実装を停止し
発注者へ確認する。決定後は「決定」「決定日」「決定者」「根拠」を追記する。

| ID | blocking | 決めること | 推奨既定 | 影響spec | 状態 |
|---|---|---|---|---|---|
| G0 | yes | 顧客ごと単独DBか、共有DB SaaSマルチテナントか | 当面は顧客ごと単独DB。共有DB販売が確定した時だけ全表tenant_id化 | 全spec | 決定済（2026-07-26） |
| G1 | yes | 第1IdPとMFA方式 | Entra ID OIDC、全内部user MFA、管理者FIDO2、local TOTP break-glass 2アカウント | identity/portal | 決定済（2026-07-26）。2026-11-29 改訂（ログインの方式 OIDC/LOCAL、管理者 2+1。下の「G1 改訂記録」） |
| G2 | yes | 派遣・準委任・フリーランス・取適法の法務監修者 | 公式資料+L0+独立Reviewでprovisional開発を進め、workplace実actor承認+動的policyを満たす実在external ReviewをM/本番gate化 | BP/compliance/archive | 開発gate決定済。R19実装decision deltaはR10 acceptance待ち |
| G3 | yes | 外部ポータルの公開ドメイン、利用規約、本人確認 | 別subdomain/chain、招待制、別identity、全portal user TOTP MFA | portal | 決定済（2026-07-26） |
| G4 | yes | freeeの契約プランと利用可能API、仕訳方針 | freeeを会計の正、公式OAuth/API+CSV fallback、legal entity別connection | accounting | 決定済（2026-07-26） |
| G5 | yes | Peppol Certified Service Provider | ファーストアカウンティングPeppol AP API、provider adapter、PDF/email併存 | JP PINT | 決定済（2026-07-26） |
| G6 | yes | 雇用勤怠の正（本システム/freee/客先） | 本システムを雇用勤怠の正、客先工数分離、freeeはdownstream/照合 | attendance | 決定済（2026-07-26） |
| G7 | no | 承認金額閾値と承認者 | 組織上長→財務/管理者。閾値は設定画面で管理 | approval | 未決 |
| G8 | no | 顧客/BPポータルで公開する文書種別 | 顧客=見積/注文請/契約/検収/請求、BP=発注/検収/BP請求/支払状況 | portal | 決定済（2026-08-16、S13 T081で推奨既定を採用・記録） |
| G9 | no | 要員経費の精算先 | 本システムで申請・承認、会計確定はfreee | engineer/accounting | 決定済（2026-08-17、S14にて推奨既定を採用・記録。詳細は engineer-self-service-portal-v2/review-ledger.md の「G9 決定記録」） |
| G10 | no | AI実プロバイダとデータ送信許可 | mock/ruleを既定維持。実AIはPIIマスキングとDPA承認後 | AI/security | 決定済（2026-08-20） |

## G2 R21 canonical payload sync docs-only fix（2026-08-11）

- Base `18ace09f030d630e6fd1d8d98aa7188800e4133a`のR10差戻しに対し、§9.1 authoritative canonical payloadへ`recipientDisplaySnapshotHash`と`companyConfigSnapshotHash`を明示追加する。
- business key計算、`t_document_delivery`の同名保存列、G2-DEL-17 canonicalizer単体assertは同一2 hashを使用し、A→Bでhash/key/groupを変更、B→Aで元A resultを再利用する。R8.5/R8.6 traceはR10確認済みのため変更しない。
- R21-P1-01はOPEN、R21-P2-02は`VERIFIED_CLOSED_BY_R10`。R10の`ACCEPTED_FOR_IMPLEMENTATION`前はV102/DDL/code/testを変更せず、T066未完了、S10 `IN PROGRESS`、S12 `NOT READY`を維持する。

## G2 R21 second follow-up docs-only decision delta（2026-08-11）

- R21再ReviewはFAIL（P0=0、P1=1、P2=1）。R19-P1-01は`OPEN / DECISION_DELTA_REWORK_REQUIRED`であり、
  `ACCEPTED_FOR_IMPLEMENTATION`、V102、DDL、Java、HTML、JS、CSS、message、test、seed、DB変更を禁止する。
- deliveryはclient idempotency keyと業務一意keyを分離し、`delivery_business_key`を時刻非依存のstable snapshot/recipient-display/company-config実render content hash/証跡/版basisから作って同一入力を1 delivery・1 rendition group・3 rendition・1 notificationへ収束させる。legacy NULL rowのdownload契約も分離する。
  future candidateは`future_slot=1`で1件へ直列化し、成功transitionだけ同一CAS transactionでNULL化し、失敗・rollback・時刻経過では維持する。worker snapshot不在はID/hash同時NULL、worker項目省略、明示NULL sentinelで生成継続する。R8.5 legacy/R8.6 previewのtrace番号を一意化する。
- 新decision IDは`G2-IDEMPOTENCY-01`、`G2-EFFECTIVE-PERIOD-01`、`G2-DELIVERY-IMMUTABILITY-01`、
  `G2-CREDENTIAL-CRYPTO-01`、`G2-SOURCE-FREEZE-01`を維持し、direct regressionは121件から122件へ拡張した。P1-02/P1-03/P1-04/P2-01はVERIFIED_CLOSEDを維持する。
  旧11 ID、tenant/workplace/G0、V102〜V108予約は維持する。
- T066未完了、S10 `IN PROGRESS`、S12 `NOT READY`、ACTIVE化・本番generate/delivery・production authorization禁止を維持する。

## G0 決定記録

- ID: G0
- 決定: 現在の正式な配備方式は、顧客ごとに独立したデータベースを使用する方式とする。現在は共有データベースSaaSの全表tenant_id化を実施しない。
- 決定日: 2026-07-26
- 決定者: 発注者
- 理由: 顧客間のデータ境界をデータベース単位で明確に保ち、現行の単一データソース、認証、ジョブ、ファイル、バックアップ運用を大きく変更せずに顧客別運用を開始できるためである。共有DB化に伴う全表、全SQL、非HTTP経路、キャッシュ、ファイル、外部連携、バックアップの同時改造による漏洩・移行・運用リスクを現時点で負わない。
- V59の扱い: V59は作成しない。従来のV59予約は取消し、永久欠番として保持する。将来、共有DB SaaSを再承認してtenant実装を再開する場合も、V59を補完・再利用せず、その時点のFlyway最新番号`latest + 1`を新しいmigration番号として採番する。V60以降が適用済みの場合、V59を追加してはならない。過去migrationの改変とout-of-order適用は禁止する。
- 共有DB方案の延期範囲: 全表`tenant_id`、`TenantContext`、tenant interceptor、tenant単位のUNIQUE/FK、共有DB用の認証・Scheduler・Async・Cache・File・Export・通知・Webhook、tenant単位backup/restore、全表cross-tenant isolation testを延期する。延期は未実装を意味し、実装済みとは扱わない。現行の独立DB境界、既存認証、データスコープ、ファイル参照検証は削除しない。
- 共有DB改造の再開条件: SaaS販売方式を正式に採用する事業決定、共有DBの契約・運用要件、法務/セキュリティ/バックアップ・復元要件、移行・容量計測計画が承認され、発注者がG0を再開決定した時点とする。その時点でtenant inventory、requirements、design、tasks、migration採番を再確認し、V59を再利用せず、当時の`latest + 1`から新しいtenant実装計画を作成する。現在のT002/F1を自動開始してはならない。
- 影響するspecへ反映したファイル: `.kiro/specs/README.md`、`customer-product-expansion-2026/README.md`、`dependency-matrix.md`、`parallel-execution-plan.md`、`gate-0-readiness-report.md`、`task-start-conversations.md`、`multi-company-tenant-isolation/requirements.md`、`design.md`、`tasks.md`、`tenant-inventory.md`。

## G1〜G6 決定記録

- 決定日: 2026-07-26
- 決定者: 発注者の明示委任に基づくCodex
- 決定内容: `gate-decisions-g1-g6.md` を唯一の詳細な正とする。
- 実装許可: G1〜G6のarchitecture decisionは確定したため、先行specとmigration条件を満たすtaskは設計・実装を開始できる。
- 本番gate: 法務専門家承認、実freee plan/company ID、Peppol契約/sandbox、法人別36協定/就業規則等は、
  未確認のまま本番releaseまたは該当M taskをPASSにしてはならない。
- 原則: 外部契約・専門家署名が未取得でも、公式contract fixture、mock、WireMock、provisional field mappingで
  基盤実装を進められる。実環境を確認したと虚偽記録してはならない。
- 影響するspec: identity、archive、BP、dispatch、portal、accounting、JP PINT、attendance、engineer portal。

## G1 改訂記録（2026-11-29）

- ID: G1（改訂）
- 決定: ログインの方式を配備の設定 `LOGIN_MODE`（`OIDC`・`LOCAL`）で1つに決める。管理者は日常の管理者2名と緊急の口座1つ（`admin` と別）。
  break-glass incident は起票1名＋承認1名。配備の設定による緊急の入口（4時間以内・ticket ごとに1回）を設ける。LOCAL の方式の権限の高い
  操作は TOTP の session と15分以内の確認を求める。詳細は `gate-decisions-g1-g6.md` §2.1。
- 決定日: 2026-11-29
- 決定者: 利用者（発注者）
- 理由: 1つの企業へ納品し、その企業の IT が自社の AWS へ配備する形で、IdP を持たない企業でも全ての機能（NF07 を含む）を使えるようにし、
  少人数の管理者（2+1）で運用と緊急時の回復ができるようにするため。
- 実装: ENT-AUTH-F1（`codex/ent-login-mode-20261130`）。配備の手順は `production-launch/deploy-runbook.md` §1.0（43〜45）・§5。

## G2 開発gate改訂記録

- ID: G2-DEV-GATE
- 決定: `コンプライアンス責任者`はruntime roleとし、特定の自然人を開発時に固定しない。公式資料、版、確認日、
  effective periodを持つmappingがL0と独立Reviewを通過した時点を`PROVISIONAL_REVIEWED`とし、task 0完了および
  後続開発を許可する。runtime assignment、実actorの承認event、外部専門家Reviewは`ACTIVE`化、M PASS、
  法定帳票の本番交付に必要なrelease gateとする。
- 決定日: 2026-08-09
- 決定者: 発注者
- 根拠/理由: 開発中の個人指名を要求すると、未実装のruntime assignmentと承認eventがtask 0の前提になる循環gateを
  生じる。role、権限、監査、未指名時fail-closedを先に実装し、実在actorは運用開始時に有効期間付きで指名する。
  交代時は旧assignmentを終了して新assignmentを追加し、過去の承認・帳票snapshotを上書きしない。
- 影響するspecへ反映するファイル: `gate-decisions-g1-g6.md`、`README.md`、
  `dispatch-outsourcing-compliance-ledger/requirements.md`、`design.md`、`tasks.md`、`field-mapping.md`、
  `review-ledger.md`、S10/R10派工対話、T060 task対話。

## G2 R19-P1-01 implementation decision delta

- ID: `G2-R19-IMPLEMENTATION-DELTA`
- 状態: `PROPOSED_FOR_R10_REVIEW / ACCEPTED_FOR_IMPLEMENTATION待ち`
- 発注者指示日: 2026-08-11
- 決定案: mapping=tenant scope、assignment=workplace scope、contract workplace=profileからserver-side解決、
  tenant ACTIVEとworkplace delivery authorizationを分離する。reviewer typeは完全動的設定、policyはmapping versionへfreezeし、
  group AND/type OR/minimum distinct reviewerで評価する。approval/external review/statusはappend-only reducer、
  mapping/policy/gateの3 canonical hash、ACTIVE 18-step transaction（旧R19案）、formal generate/preview、過去downloadを固定する。
- data model: 旧deltaの「9 physical table」案をR21で具体化し、現行候補は9 domain table + 共通`t_compliance_operation_ledger`、
  source freeze trigger、`t_document_delivery`のmapping/policy/gate/rendition/snapshot列とする。
- migration: common V99は永久欠番、migration-dev V100はcommon再利用禁止、common V101は既存用途維持、
  S10 follow-up=V102、S12〜S17=V103〜V108。V84/V85/V101を変更しない。
- G0: deployment tenantはserver設定から取得しrequest値を信用しない。現行独立DBを維持し、共有DB完成とは扱わない。
- history: `GATE-T066-HISTORY`は`TRACKED P2 / production release gate`へ分離し、S10 PASS/S12開始は阻害しない。
  未実装・未受入であり、対象history fieldを必要とするproduction帳票は禁止する。
- 実装gate: R10が`ACCEPTED_FOR_IMPLEMENTATION`を明示するまでdocs-only。R19-P1-01/T066を実装担当がcloseせず、
  ACTIVE化、本番generate/delivery、production authorization、S12開始を行わない。
- 詳細: `dispatch-outsourcing-compliance-ledger/g2-gate-decision-delta-r19-p1-01.md`。

## G8 決定記録（S13 T081 にて推奨既定を採用）

- ID: G8
- 決定: 顧客/BPポータルで公開する文書種別を、decision tableの推奨既定に従い以下のallow-listとして確定する。
  - 顧客: 見積 / 注文請 / 契約 / **作業報告** / 検収 / 請求
  - BP: 発注 / 検収 / BP請求 / 支払状況
  - allow-list外（見積の原価情報、営業memo、他社情報、要員の個人情報、支払金額詳細の社内設定等）は公開しない。
- 決定日: 2026-08-16
- 決定者: S13主実装（blocking=noのため推奨既定の記録。発注者の明示委任に基づく）
- 根拠: `requirements.md` R2.1（顧客は見積・注文請・契約・作業報告・検収・請求を閲覧/download）・R3.2/R3.3（BPは発注・検収・請求・支払状況）が推奨既定を明示しており、推奨既定どおり。顧客の「作業報告」はR2.1で明示されているため、G8推奨既定（顧客=見積/注文請/契約/検収/請求）へ**要件が明示する行のみ追加**した。追加はここだけであり、allow-list外を「たぶん見せてよい」で追加しない。
- 詳細なpermission×画面×field matrixとthreat modelは `external-customer-bp-portal/field-inventory.md` を正とする。
- 影響するspecへ反映したファイル: `decision-log.md`、`external-customer-bp-portal/field-inventory.md`（新規）、`external-customer-bp-portal/review-ledger.md`（新規）。

## G10 決定記録（S17 T109 にて推奨既定を採用）

- ID: G10
- 決定: mock/rule providerを既定として維持する。実データ（氏名・連絡先・住所・口座・自由記述PII、およびallowlist外field）を外部AIへ送らない。Gemini等の実providerは、DPA締結・region確定・学習利用禁止（training opt-out）・送信allowlist・保存期間が発注者承認され `GATE-S17-G10-PROD` が閉じるまで production で有効化しない。
- 決定日: 2026-08-20
- 決定者: S17主実装（blocking=noのため推奨既定の記録。発注者の明示委任に基づく。G8/G9と同型）
- 根拠: `decision-log.md` の推奨既定、`gate-0-readiness-report.md` 「mock/ruleと実送信禁止を採用する場合、現時点の追加回答は不要」、現行 `ai.provider: mock`。送信field・mask・保存期間・metricの正本は `ai-feedback-learning/g10-pii-allowlist.md`。禁止属性は `design.md` §5.2 を決め直していない。
- 本番gate: security / HR / product owner の実署名とDPAが未取得のまま、実データ外部送信および本spec M taskの本番PASSをしない。
- 影響するspecへ反映したファイル: `decision-log.md`、`ai-feedback-learning/g10-pii-allowlist.md`、`ai-feedback-learning/g10-allowlist.json`、`ai-feedback-learning/design.md`、`ai-feedback-learning/tasks.md`、`ai-feedback-learning/review-ledger.md`。

## 決定テンプレート

```text
- ID: Gx
- 決定:
- 決定日:
- 決定者:
- 根拠/契約プラン/法務確認資料:
- 影響するspecへ反映したファイル:
```

## productivity-search-saved-view (S05) スコープ調整決定記録

- ID: S05-SCOPE
- 決定: 保存ビュー（R3.1）は「検索抽出フィルタ (filter)」および「ページサイズ (pageSize)」の保存に限定し、表示列選択 (columns) および動的ソート (sort) は次回機能拡張へ縮小する。一括操作（R4.1/R4.2）は要員・案件のステータス一括変更（2段階 REST API `/preview` -> `/apply`）に限定し、画面上のチェックボックス選択ツールバー・モーダルおよび担当変更・タスク作成・エクスポート選択を次回機能拡張へ縮小する。
- 決定日: 2026-07-31
- 決定者: 発注者（Round 3 独立 Review 判定の明示決定）
- 根拠/理由: UI コンポーネント依存と複数画面への影響を分離し、API 基盤およびコア機能のセキュリティ・整合性を最優先で確立するため。
- 影響するspecへ反映したファイル: `.kiro/specs/productivity-search-saved-view/requirements.md` (R3.1, R4.1, R4.2, §9)、`design.md` (§4, §5, §9)、`tasks.md` (B1, B2)。

## accounting-payment-integration (S15) G4/G9 決定記録

- ID: S15-G4-MAPPING-01
- 決定: freee 外部マスタの正規識別子を一意に確定する（開発・テストは公式準拠の `PROVISIONAL`、実本番マスタIDは本番Release Gateとして分離管理）。
  1. `CUSTOMER_PARTNER`: `partner.id` (Numeric ID string, JSON送信時 数値 `partner_id`)
  2. `BP_PARTNER`: `partner.id` (Numeric ID string, JSON送信時 数値 `partner_id`)
  3. `ACCOUNT_SALES`: `account_item.id` (Numeric ID string, JSON送信時 数値 `account_item_id`)
  4. `ACCOUNT_PURCHASE`: `account_item.id` (Numeric ID string, JSON送信時 数値 `account_item_id`)
  5. `ACCOUNT_EXPENSE`: `account_item.id` (Numeric ID string, JSON送信時 数値 `account_item_id`)
  6. `TAX_SALES_10`: `tax_code` (Numeric Integer, 例: `34` 課税売上10%, JSON送信時 数値 `tax_code: 34`)
  7. `TAX_PURCHASE_10`: `tax_code` (Numeric Integer, 例: `21` 課対仕入10%, JSON送信時 数値 `tax_code: 21`)
  8. `TAX_EXPENSE_10`: `tax_code` (Numeric Integer, 例: `21` 課対仕入10%, JSON送信時 数値 `tax_code: 21`)
  9. `SECTION`: `section.id` (Numeric ID string, JSON送信時 数値 `section_id`)
  10. `COST_CENTER`: G4 方針に基づき freee `SECTION` (`section.id`) へ写像する。
  未許可の object_type は fail-closed (`return false`) とする。マッピング検証時は allow-list された canonical snapshot のみを保存する。
- 決定日: 2026-08-18
- 決定者: 発注者委任に基づく S15 設計
- 根拠: freee 公式 API 仕様（税区分は数値 `tax_code: 34`/`21`、取引先/勘定科目/部門は数値 `id`）に完全準拠し、未定義識別子の曖昧さを排除するため。
- 影響するspecへ反映したファイル: `.kiro/specs/accounting-payment-integration/design.md`, `canonical-mapping.md`, `requirements.md`, `tasks.md`

- ID: S15-G4-STATE-LEASE-01
- 決定: ジョブ状態機械・リース・取消補償を確定する（platform-invariants §8 表3 準拠）。
  1. `claimJob` は `status IN ('PENDING', 'RETRYABLE') AND (next_retry_at IS NULL OR next_retry_at <= NOW()) AND (lease_expires_at IS NULL OR lease_expires_at <= NOW())` を条件とし、`lease_token` (UUID) と `lease_expires_at = NOW() + 15m` を設定する。
  2. 取消権限の種別分離:
     - `SALES_INVOICE_SYNC`: `PENDING`, `RETRYABLE`, `RUNNING` からの取消を許可。
     - `BP_PURCHASE_SYNC`: `PENDING`, `RETRYABLE` のみ許可（`RUNNING` 取消は 400 `CANNOT_CANCEL_IN_FLIGHT` で拒否）。
     - `EXPENSE_DEAL_SYNC`: `PENDING`, `RETRYABLE` のみ許可（`RUNNING` 取消は 400 `CANNOT_CANCEL_IN_FLIGHT` で拒否）。
     - `SALES_INVOICE_CANCEL`: 全状態からの取消を 400 `CANNOT_CANCEL_CANCELLATION_JOB` で拒否（終端）。
     - `PAYMENT_SYNC`: `PENDING`, `RETRYABLE`, `RUNNING` からの取消許可（副作用なし）。
  3. `SALES_INVOICE_SYNC` の HTTP 送信中に取消され外部取引が作成された場合、完了 CAS は失敗し、同一トランザクション内で `t_integration_job_event`（`to_status='CANCELLED'`, `safe_detail="CANCELLED_EXTERNALLY_CREATED (externalDealId=...)"`）を記録し、補償ジョブ (`SALES_INVOICE_CANCEL`) を自動 enqueue する（Tx 失敗時は全 rollback）。
  4. stale 回収は個別 CAS (`WHERE id=? AND status='RUNNING' AND lease_token=?`) で `RETRYABLE` に戻し、`t_integration_job_event` を同一トランザクションで記録する。再送前には外部取引照合を行い、二重登録を防止する。
- 決定日: 2026-08-18
- 決定者: 発注者委任に基づく S15 設計
- 根拠: R3 指摘 P1-02 の完全解消。
- 影響するspecへ反映したファイル: `.kiro/specs/accounting-payment-integration/design.md`, `tasks.md`

- ID: S15-G4-MULTINODE-01
- 決定: multi-node 環境における 401 トークンリフレッシュは、**DB トランザクション外で HTTP を実行する 3段階リース・Fencing・CAS 状態機械** により直列化する。
  - Step 1 (短期 DB Tx): `token_version = observedTokenVersion` かつ `(refresh_lease_expires_at IS NULL OR refresh_lease_expires_at <= NOW())` を条件に `refresh_lease_token` (UUID) と `refresh_lease_expires_at = NOW() + INTERVAL 45 SECOND` を更新してコミット。更新成功した 1 ノードのみが外部呼出権を獲得。0 件更新の他ノードはコミット済み現在行を再読込し、`token_version > observedTokenVersion` なら新トークンを即時再利用、他ノードが lease 保有中ならバックオフ (500ms, 1000ms, 2000ms 計3回) 後に再読込。3回待機後も更新未了の場合は `TokenRefreshInProgressException` (`error_code = 'TOKEN_REFRESH_IN_PROGRESS'`) を送出し、呼び出し元 Job を `RETRYABLE (5s)` へ遷移。
  - Step 2 (DB Tx 外): リース保有ノードが freee OAuth トークン更新エンドポイントを呼出（Connect 5s, Read 10s, 最大 15s タイムアウト設定）。
  - Step 3 (短期 DB Tx): Fencing CAS `WHERE id = ? AND token_version = #{observedTokenVersion} AND refresh_lease_token = #{uuid}` により新トークン暗号文、`token_version = token_version + 1`, `last_refreshed_at = NOW()`, `status = 'CONNECTED'`, `refresh_lease_token = NULL`, `refresh_lease_expires_at = NULL` を更新してコミット。CAS 失敗（遅延でリース奪取等）時は新トークンを破棄して再読込。
  - OAuth エラー `invalid_grant` 時は `status = 'REAUTH_REQUIRED'` を設定し再認証を要求。
- 決定日: 2026-08-18
- 決定者: 発注者委任に基づく S15 設計
- 根拠: R3 指摘 P1-03、および「DB transaction内でHTTPを呼ばない」原則（platform-invariants §3.3）の完全遵守。
- 影響するspecへ反映したファイル: `.kiro/specs/accounting-payment-integration/design.md`, `tasks.md`
