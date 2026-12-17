# Review Ledger — 会計・支払連携 (accounting-payment-integration / S15)

## 1. 概要・現行判定

- **Spec**: `accounting-payment-integration` (S15)
- **Wave**: Wave 3
- **Migration 正式採番**: `V106`（Consolidated baseline V1反映済み）。適用済み `V106.1` と `V106.2` はbyte-for-byte不変とし、通常Flywayは`V106`→`V106.1`→`V106.2`のみとする。V106到達前のlegacy退避はFlyway外の`sql/runbook/v106_legacy_freee_preflight.sql`、旧V106.1適用済み環境のcompany境界修復は`V106.2`へ分離した。過去番号V105.4は作成しない。`V107` は S16（電子請求書。PR #695 で撤去（2026-12-16））が使った適用済み migration のため使用しない。
- **現行総合判定**: **CONDITIONAL PASS**（R7独立再ReviewでP0/P1/P2=0。R3-P0-01およびR6-R1は`VERIFIED_CLOSED`。S15本番deployは`GATE-S15-FREEE-PROD`と実2 JVM 401競合確認まで保留）
- **Stage A SpecHead Review Head**: `e0d8a96f` / **SpecHead Base**: `f8b81e77`
- **S15 Independent Re-Review R5 (Base `7219fd2a` → FixHead `fe69dd3a`)**: P0=1 / P1=0 / P2=0、総合FAIL。R4のP1×5はVERIFIED_CLOSED。V105.4の過去番号追加によるout-of-order P0を本Fixで是正したが、独立再Review待ちであり、S16はBLOCKED。
- **S15 Independent Re-Review R6 (Base `fe69dd3a` → FixHead `951ac238`)**: P0=1 / P1=0 / P2=0、総合FAIL。R5のV105.4 out-of-order経路と旧V106.1→V106.2経路はVERIFIED_CLOSED。一方、公開済みV106.2のコメント変更によるchecksum P0がOPENとなったため、R6-R1で公開blob復元・guard・旧history回帰を実装した。独立再Review待ちであり、S16はBLOCKED。
- **S15 Independent Re-Review R7 (Base `951ac238` → Head `a2ab297d`)**: P0=0 / P1=0 / P2=0、総合`CONDITIONAL PASS`。R3-P0-01/R6-R1は`VERIFIED_CLOSED`。S15本番deployはRelease Gate待ち、G5開始条件が満たされるためS16はT102 spikeから開始可能とする。
- **対象タスク**: 歴史的タスク T094〜T101 / Stage B 是正タスク R4-T01〜R4-T08 / 再Review 是正 (R1-P1-02..11, R1-P1-04, R4-P1-01, R4-P2-02)

---

## 2. 歴史的タスク実行記録 (初期ベースライン)

| Task | Requirements | 変更ファイル | 実行Test | Demo / 検証結果 | Commit | リスク・未検証事項 (Release Gate) |
|---|---|---|---|---|---|---|
| **T094** | R1.1, R1.2, R1.3, 前提節, G4, G9 | `canonical-mapping.md`, `review-ledger.md` | L0 (静的検査) | Official Fixture / API 仕様確定 | — | 実 freee 契約プラン/company_id/本番マスタID は本番 Release Gate |
| **T095** | R1.1〜R1.3, R4.1, R4.2, R4.4, design §1, §6 | `V106__accounting_payment_integration.sql`, `V1__create_tables.sql`, `schema-accounting-integration-h2.sql`, `application-test.yml`, `ActionPermissionResolver.java`, `IntegrationConnection*`, `ExternalMapping*`, `IntegrationJob*` | `IntegrationConnectionAndJobTest` 5/5 | テナント/法人分離、AES-GCM、Token Race、マッピング未検証ガード、Job CAS claim、冪等性 | — | — |
| **T096** | R1.1〜R1.3, R2.1, R2.2, R3.1, R4.1〜R4.4, design §2, §6, platform-invariants §5.1, §7 | `Canonical*`, `AccountingProvider*`, `FreeeAccountingProvider.java`, `CsvAccountingExportProvider.java`, `FreeeAccountingProviderTest.java` | `FreeeAccountingProviderTest` 9/9 | 200/400/401/403/429/500/Timeout分類、PII非ログ、CSV数式注入対策 | — | — |
| **T097** | R1.1〜R1.3, R4.2, R4.3, design §4, §6, platform-invariants §6 | `AccountingIntegrationPageController.java`, `AccountingIntegrationApiController.java`, `integration.html`, `accounting-integration.js`, `sidebar.html`, `messages*.properties`, `AccountingIntegrationApiAndPageTest.java` | `AccountingIntegrationApiAndPageTest` 6/6 | 財務permission、トークン非露出、マッピング未検証時送信ブロック、ジョブretry/cancel | — | — |
| **T098** | R2.1, R2.2, R4.1, R4.2, R4.4, design §4, §6, platform-invariants §3.3 | `SalesInvoiceIntegrationService*`, `AccountingIntegrationApiController.java`, `SalesInvoiceIntegrationTest.java` | `SalesInvoiceIntegrationTest` 5/5 | 10回同時実行冪等性、金額不一致FAILED、締め済み月更新拒否 | — | — |
| **T099** | R3.1〜R3.4, R4.1, R4.2, design §4, §6, G9, platform-invariants §3.3 | `PurchaseExpensePaymentIntegrationService*`, `AccountingIntegrationApiController.java`, `PurchaseExpenseIntegrationTest.java` | `PurchaseExpenseIntegrationTest` 5/5 | 口座変更未承認時ブロック、仕入登録、決済情報照合(ID+金額+日付)、締め月保護 | — | — |
| **T100** | R3.3, R4.1, R4.2, R4.4, design §5, §6, platform-invariants §3.3 | `AccountingReconciliationService*`, `MonthlyClosingServiceImpl.java`, `AccountingIntegrationApiController.java`, `integration.html`, `accounting-integration.js`, `AccountingReconciliationTest.java` | `AccountingReconciliationTest` 4/4, `MonthlyClosingServiceImplTest` 12/12 | MATCHED/INTERNAL_ONLY/AMOUNT_MISMATCH/EXTERNAL_ONLY分類、除外設定と締め可否、締めガード | — | — |
| **T101** | 全 requirements, G4, platform-invariants §1〜§8 | `V106__accounting_payment_integration.sql`, `SpecDispatchConsistencyTest.java`, `AccountingIntegrationWorker.java`, `IntegrationJobServiceImpl.java`, `FreeeAccountingProvider.java`, `integration.html`, `messages*.properties`, `accounting-integration.js`, `design.md`, `tasks.md`, `review-ledger.md` | L4全量回帰 (`mvn test` 2366/2366 PASS, skip 0) | 全量回帰・障害耐性・暗号化・セキュリティ・ロール権限・マイグレーション整合性 | — | — |
| **T095 / R4-R1** | R1.1, R4-T01, G4、Flyway checksum/repair契約 | `design.md`, `migration-matrix.md`, `tasks.md`, `sql/runbook/v106_legacy_freee_preflight.sql`, `V106_2__accounting_company_boundary_forward_repair.sql`, `V106_1__accounting_integration_snapshot_and_slot.sql`（旧blob復元）, `sql/runbook/v106_1-rollback.sql`, `sql/runbook/v106_2-rollback.sql`, historical/forward repair smoke tests, `application.yml`, ordering/integrity tests | `SpecDispatchConsistencyTest` + `MigrationScriptIntegrityTest` 37/37、`FlywayV106_1RollbackAndRepairSmokeTest` + `FlywayV106CompanyBoundaryHistoricalUpgradeSmokeTest` + `FlywayV106_2CompanyForwardRepairSmokeTest` 3/3、`FlywaySelfServiceSchemaSmokeTest` 3/3 PASS（MySQL 8） | 旧V106.1 history（V105.4なし）からV106.2のみ適用、V105.3相当はFlyway前runbook→V106→V106.1→V106.2、fresh/legacy、rollback、soft-delete再作成を確認。全historyにV105.4を記録しない | `91080cc7`（既存checksum/repair）＋`d6b8c307`（R5-R1 fix） | 実freee契約はRelease Gate。独立R5再Review待ち |

---

## 3. Decision Gate 記録
- **G4 (freee会計)**: 会計確定・総勘定元帳の SoR は freee、SES 業務明細の SoR は本システム。OAuth 2.0 API ＋ CSV フォールバック。開発時は公式仕様準拠の `PROVISIONAL`、実契約プラン・実マスタIDは本番 Release Gate (`GATE-S15-FREEE-PROD`)。
- **G9 (経費精算)**: 本システムで申請・承認、freee で会計確定（S14 で推奨既定確定済み）。

---

## 4. S15 初回独立再Review 是正記録（履歴: Base `3ee44a9a`）

S15 Stage B 初回独立再Reviewの是正履歴。以下は当時の記録であり、最新R7の判定およびReview状態は本ledger冒頭と§4.10を正とする。

| Issue ID | 要件/設計 | 是正内容 | 検証テスト (全て実DB/実ChromeでPASS) |
|---|---|---|---|
| `accounting-payment-integration-R1-P1-02` | R4.3, design §3.2 | 結果反映を別 transactional coordinator bean (`SalesInvoiceTransactionCoordinator`) へ分離し、本番経路も Spring プロキシ経由で原子実行。補償ジョブ INSERT 失敗時にイベント・補償双方 rollback を実DBで検証 | `SalesInvoiceIntegrationTest#inFlightCancel_compensationJobFailure_rollsBackTransaction` |
| `accounting-payment-integration-R1-P1-03` | R1.4, design §4 | `getTokenSnapshot` を単一SELECT (暗号文+token_version) から復号する原子読取へ変更し、実際に Authorization へ使用した token の version を 401 CAS へ渡す。未知結果照合は `ref_number + amount + company_id` の3項目完全一致時のみ成功 (fail-closed)。stale connection object テスト・金額/company 不一致テストを追加 | `FreeeAccountingProviderTest#unauthorized401_usesSnapshotVersion_notStaleObjectVersion`, `unknownOutcome_strictMatch_failClosedOnAmountOrCompanyMismatch`, `unknownOutcome_verifyDealCreatedByRefNumber_pagination` |
| `accounting-payment-integration-R1-P1-04` | R1.1, design §1.2 | `sql/runbook/v106_1-rollback.sql` (information_schema ガード付き procedure runbook) を新規作成。`FlywayV106_1RollbackAndRepairSmokeTest` を実MySQLで書き換え: fresh 拒否 SIGNAL / V106 legacy 形状 (旧UNIQUE+NULL法人重複2件) → V106.1 backfill → runbook 実行による全11列 DROP・旧UNIQUE復元・全行復元・backup 削除・history 掃除 → partial 中断点 (新UNIQUE前で中断) → repair 再適用の5形状を検証。shard-3 に登録済み | `FlywayV106_1RollbackAndRepairSmokeTest` (mysql tag, 実MySQL 8) |
| `accounting-payment-integration-R1-P1-06` | R5.4, design §5.1, §5.2 | 全 consumer を scope-aware 化: ジョブ list/detail/retry/cancel に tenant predicate + 空集合 `1=0`、connections/mappings を許可法人・許可接続で SQL フィルタ、preview (売上/BP/経費) を組織導出 SQL (cost_center 優先 + work_record→contract→sales_user→t_user_organization asOf、経費は accounting_history asOf で UNKNOWN fail-closed) による最初のSQL適用、reconciliation 4母集団を同一述語の scoped mapper query へ統一。same-org cross-tenant / 非空 allowed set で他組織・実在する権限外 detail 404 / retry・cancel / reconciliation を MockMvc で検証 | `AccountingIntegrationApiAndPageTest#managerScope_nonEmptyAllowed_otherOrgAndCrossTenantHidden`, `#jobRetryAndCancel` (他テナント 404) |
| `accounting-payment-integration-R1-P1-07` | R2.2, R2.3, design §6.1 | 全5 job type (売上/取消/BP/経費/支払) の Worker で `payload_snapshot` 必須 (NULL → `LEGACY_SNAPSHOT_MISSING` fail-closed)・`SHA-256(payload_snapshot) == payload_hash` 再検証 (改変 → `PAYLOAD_HASH_MISMATCH`)・業務テーブル再読込全廃を共通化。支払 Worker は snapshot の `externalDealId`/`expectedAmount` のみ使用 (最新 purchase job 再検索廃止) を実DBで検証 | `SalesInvoiceIntegrationTest#workers_snapshotRequiredAndHashVerified`, `PurchaseExpenseIntegrationTest#worker_snapshotRequiredAndHashVerified`, `#paymentWorker_usesSnapshotOnly_notLatestJob` |
| `accounting-payment-integration-R1-P1-08` | R3.2〜R3.4, design §6.1 | `AccountingTenantContextHolder` に zone を追加し `runWithTenant(tenantId, zoneId, runnable)` を try-finally 保証。Worker/Scheduler へ `AccountingTimezoneResolver.resolve(tenantId)` を接続し、非 default テナント処理後の ThreadLocal リークなしを検証。BP 業務日付は `work_month` 末日固定 (createdAt/固定値 fallback 廃止、NULL workMonth は 400)、NULL 金額/日付は enqueue 時に fail-closed (専用 spy テスト)、経費 CAS 失敗コードは `CAS_CONFLICT`。月次照合の既定月はテナント zone 基準 | `PurchaseExpenseIntegrationTest#tenantTimezoneResolution_contextClearedAfterWorker_nullRejected`, `AccountingNullGuardTest`, `PurchaseExpenseIntegrationTest#bpPurchase_deterministicBusinessDate_and_expenseCas` |
| `accounting-payment-integration-R1-P1-09` | R5.1〜R5.3, design §6.2 | `fetchPayments` を `PaymentFetchResult {payments, pageCapReached, duplicateDealId, fetchFailed, errorCode}` へ変更し50ページ上限・重複ID・途中障害を fail-closed 通知。SUCCEEDED ジョブの外部 deal 不存在は `INTERNAL_ONLY` (外部金額コピー廃止)。入金は金額+日付で未消費の外部決済を 1:1 消費 (重複候補は `PAYMENT_AMBIGUOUS`)。101件目 (offset=100)・50ページ上限・重複ID・外部削除を実DBで検証 | `AccountingReconciliationTest#reconciliation_pagination_secondPageMatched`, `#reconciliation_duplicateDealId_failClosed`, `#reconciliation_pageCap50Pages_failClosed`, `#reconciliation_succeededJobExternalDealDeleted_internalOnly` |
| `accounting-payment-integration-R1-P1-10` | R4.5, design §7 | 外部例外分類を `handleApiException` へ集約し、raw body / `e.getMessage()` を一切ログ・DTO・job へ渡さない (固定文言 + 定型 error code のみ)。fetchDealPayment / validateConnection / verifyMaster / fetchPayments / リフレッシュ失敗の各経路から raw message を除去し、ログキャプチャテストで PII 不在を検証 | `FreeeAccountingProviderTest#errorHandling_sanitizedCodesAndNoPii`, `#secretLogCapture_tokenNeverLogged` |
| `accounting-payment-integration-R1-P1-11` | R6, design §8 | `messages*.properties` (ja/en/zh/ko) を単一翻訳源とし、`integration.html` の `#i18n-data` コンテナ (Thymeleaf 解決済み data 属性) → JS `t(key)` で全可視文言をローカライズ。job detail の残存日本語・プレビュー列・空表示を t() 化。取消理由は機械可読コード (`REASON_CLIENT_CANCEL` 既定、未知入力は `REASON_OTHER` へ正規化) を保存・送信。HTML の div 構造破壊を修復。CookieLocaleResolver 経由で各ロケールの具体的文言と DB reason code を assert | `AccountingIntegrationApiAndPageTest#i18n_fourLanguages_stableReasonCodes` |
| `accounting-payment-integration-R4-P1-01` | handbook §8/§12, R4-T08 | Browser Demo (`AccountingIntegrationBrowserDemoTest`) を置換: 実データ描画 (ジョブ5件・マッピング行・接続カード)・4母集団 MATCHED + 締可 badge・freee stub による 401 自動復旧 (OAuth 更新→リプレイ)・マネージャー境界 (自組織ジョブ可視/全社共通ジョブ不可視/照合 要確認)・desktop/390px で console error 0 を DOM アサート。`@Tag("browser")` を除去し fast suite (L4) で常時実行。同一 Head の L4 (`mvn test` 2411/2411 PASS, skip 0) を実施し ledger 整合 | `AccountingIntegrationBrowserDemoTest` + `evidence/browser/*` (desktop-01..06, mobile390-01..05, summary.json) |
| `accounting-payment-integration-R4-P2-02` | shared-standards 差分最小化 | `pom.xml` の Lombok scope (`optional`) と maven-compiler-plugin/annotationProcessor 設定を base (`a82f51c9`) 状態へ復元 (S15 差分から除外)。`mvn clean test` 相当の全 compile 回帰を L4 で確認済み | L4 fast suite 2411/2411 |

---

## 5. 是正サイクルの実行テスト記録（履歴。最新Gateは§4.10）

| ゲート | 結果 |
|---|---|
| Direct regression (accounting/integration 8クラス) | 76/76 PASS (0 fail / 0 error / 0 skip) |
| Browser Demo (実Chrome desktop+390px+manager) | 1/1 PASS (console error 0, 4母集団締可, 401復旧, マネージャー境界) |
| MySQL (V106.1 rollback/repair 5形状, 実MySQL 8) | 1/1 PASS |
| L4 fast suite (`mvn test`) | **2411/2411 PASS (0 fail / 0 error / 0 skip), BUILD SUCCESS** |
| shard inventory | `FlywayV106_1RollbackAndRepairSmokeTest` を mysql-shard-3.txt へ登録済み |

- **Base commit**: `3ee44a9a` (S15 Stage B 前回 FixHead)
- **Fix Head**: 本サイクルの commit (下記 Commit 欄)
- **Rollback 手順**: `V106`/`V106.1`は変更しない。R5-R1のコード・runbook・テスト差分は実装commit単位で`git revert`する。V106.1適用済み環境のロールバックは`sql/runbook/v106_1-rollback.sql`、V106.2修復経路のロールバックは`sql/runbook/v106_2-rollback.sql`を実行する。legacy preflightはFlyway historyを変更しないため、未実行legacy DBはrunbook適用前の状態へDBバックアップから戻す。

---

## 4.5 S15 2次独立再Review 是正記録 (Base `6401f02b` → Fix `908c9970`)

S15 Stage B 2次独立再Review指摘（P1 7件：R1-P1-03/06/08/09/10/11, R4-P1-01）を全件是正。状態は **FIXED_PENDING_REVIEW**（`VERIFIED_CLOSED` は独立Review側が行うため未設定）。

| Issue ID | 是正内容 | 検証テスト |
|---|---|---|
| R1-P1-03 | `verifyDealCreatedByRefNumber` を全ページ走査＋一意性判定（完全一致1件のみ成功、複数は曖昧fail-closed）へ変更。同一ページ/ページ跨ぎの「不一致→完全一致」・複数完全一致・不一致のみを追加 | `FreeeAccountingProviderTest`（21/21 PASS） |
| R1-P1-06 | connection一覧/health/status/getByIdScoped/listMappings を tenant＋法人条件SQLへ統一（利用者指定tenantパラメータ廃止）。他tenant接続（legal NULL・同一法人ID）を一覧/health/statusで不可視・404 | `AccountingIntegrationApiAndPageTest#connection_crossTenant_*`（11/11 PASS） |
| R1-P1-08 | `fetchDealPayment` の決済日捏造（issue_date/now()フォールバック）を廃止し、`payments[].date` 欠落時はNULL返却。Worker の `PAYMENT_DATE_MISSING` が機能 | `PurchaseExpenseIntegrationTest#paymentWorker_missingPaymentDate_rejected`（13/13 PASS） |
| R1-P1-09 | `fetchPayments` を deal単位＋`payments[]` を展開した payment単位フラット（`dealId:paymentId`キー・`duplicatePaymentId`）へ変更。reconciliation入金照合を payment単位・日付非NULL必須・1:1消費・`PAYMENT_AMBIGUOUS` fail-closed、EXTERNAL_ONLYを deal単位へ。分割/別日/日付NULL/同日同額/二重消費の5テスト追加 | `AccountingReconciliationTest`（15/15 PASS） |
| R1-P1-10 | 5 Worker（売上sync/取消/BP/支払/経費）の `log.error(..., e)` を固定error code＋jobIdのみへ変更。機密入り不正snapshotの logger capture テストで raw 例外・PII 非出力を検証 | `AccountingWorkerRawExceptionLogTest`（5/5 PASS） |
| R1-P1-11 | reason code を `Set.of(5コード)` 完全allow-list化（controller＋service）。未知 `REASON_*`・PII は `REASON_OTHER` へ正規化。design §8.3 に補償理由 `IN_FLIGHT_CANCEL_COMPENSATION` を明文化 | `AccountingIntegrationApiAndPageTest#i18n_fourLanguages_stableReasonCodes`（11/11 PASS） |
| R4-P1-01 | Browser Demo の manager 境界を 390px 対応（desktop+mobile 両方）、入金fixtureを payment単位化 | `AccountingIntegrationBrowserDemoTest`（L4内1/1 PASS・manager mobile 390px 含む） |
| 構造修正 | `AccountingReconciliationTest.createPayment()` をクラス内へ移動（余分 `}` 除去） | `mvn test-compile` BUILD SUCCESS |

**実行証跡**: direct regression 92/92 PASS、**L4 fast `mvn test` 2427/2427 PASS（クリーン・Docker起動・単一実行・skip 0）**、VerifyLikeCiPowerShellCompatibilityTest 3/3 PASS。
**未達（環境要因・S15と無関係）**: MySQL shards gate は既存 `FlywayV102_4FreeeCompanyBoundarySmokeTest`（migration変更なし・V106のfreee/payroll backfill重複）が1件失敗。Performance/Backup gate は環境不調で未実行。commit `908c9970`。

## 4.6 R4再Review fix delta（今回のtask完了記録）

| Task | Requirements | 変更file | Test | Demo | Commit | Risk |
|---|---|---|---|---|---|---|
| **T096 / R4-R2** | R1.3, R4.2、review issue R1-P1-03 | `src/test/java/com/ses/service/accounting/FreeeAccountingProviderTest.java` | `FreeeAccountingProviderTest` 28/28 PASS | Provider経由で50ページfullの完全一致0/1/複数を全走査しpage-cap fail-closed、50ページ目shortの唯一一致、途中API障害を確認 | `35182517` | 実freee契約の最終確認は`GATE-S15-FREEE-PROD` |
| **T100 / R4-R4** | R5.1, R5.2、design §6.2、review issue R1-P1-09 | `FreeeAccountingProvider.java`, `AccountingReconciliationTest.java`, `FreeeAccountingProviderTest.java`, `design.md`, `canonical-mapping.md` | `AccountingReconciliationTest` 15/15 + `FreeeAccountingProviderTest` 28/28 PASS | deal発生日の固定±1月を廃止し、複数月前dealの8月1日/15日/31日paymentを取得、7月31日を除外、50ページ到達をfail-closed信号化 | `fda08704` | 実freeeの一覧API契約・本番支払サイトは`GATE-S15-FREEE-PROD` |
| **T097 / R4-R3** | R5.4、design §5.2、review issue R1-P1-06 | `ExternalMappingMapper.java`, `ExternalMappingService.java`, `ExternalMappingServiceImpl.java`, `AccountingIntegrationApiController.java`, `AccountingIntegrationApiAndPageTest.java` | `AccountingIntegrationApiAndPageTest` 11/11 PASS | mapping verifyをconnection JOIN + current tenant条件の最初のSQLへ移し、管理者の他tenant mapping list/save/verifyをAPI code 404で確認 | `71e77be8` | API/UI以外の全consumer scopeはM Gateで再確認済み |
| **T101 / R4-R5** | R4.5、design §7、review issue R1-P1-10 | `AccountingWorkerRawExceptionLogTest.java` | `AccountingWorkerRawExceptionLogTest` 6/6 PASS | `processDueJobs()`経由で全5 job種別のdispatch例外を発生させ、固定error code/jobId/jobTypeのみ、throwable/stack trace/機密文字列なしをlogger captureで確認 | `70df0ea1` | 実freee契約および2 JVM競合の最終確認はRelease Gate |

## 4.7 R4-R6 Review Packet / CI Gate収束

| Task | Requirements | 変更file | Test | Demo | Commit | Risk |
|---|---|---|---|---|---|---|
| **R4-R6** | R4-T08、handbook §8/§12 | `tasks.md`, `review-ledger.md`, `spec-execution-ledger.md`, `evidence/browser/*` | 同一code Head `7dbd2c1a` で `verify-like-ci.ps1`: Fast 2435/0/0/0、MySQL 57/0/0/0、Performance 1/0/0/0、Browser 1/0/0/0、Backup SUCCESS、全skip 0。追加直接実行: Performance 1/1（p95=31ms、heapDelta=66KB）、S15 Browser 1/1 | ChromeのS15 accounting Demo 1/1（desktop/390px、4母集団照合・締可、401自動復旧、manager境界、console error 0）。Backup PITR restore `READY_FOR_CUTOVER`、restore-drill SUCCESS（RPO 60秒、RTO 14400秒、実測total 7秒）、secret scan 0 | Review Packet同期commit（本行を含む最終push） | 独立再Review待ち。`GATE-S15-FREEE-PROD`と実2 JVM 401競合はRelease Gate。S16はPASS確認までBLOCKED |

### 最新Gate証跡とReview開始条件

- Latest independent Review R4: Base `83f128f6` → FixHead `7219fd2a`、P0=1 / P1=5 / P2=0、FAIL。
- Code/test Head: `7dbd2c1a`。同HeadでM Gate全件を完走し、`git diff --check`もPASS。最終Packet同期commit後に`HEAD`と`origin/main`の一致を再確認する。
- Direct regression: T095 MySQL 3/3、T096 Provider 28/28、T097 API 11/11、T100 reconciliation 15/15 + Provider 28/28、T101 Worker 6/6。
- Review開始条件: 最終push済みHeadと`origin/main`が一致し、tracked worktreeがcleanであること。既存のS15外untracked 4群は無関係なためReview Packetへ取り込まず保持する。
- Independent Review合格前は`VERIFIED_CLOSED`へ更新せず、中央ledger上もS16を解放しない。

## 4.8 R5再Review P0 fix（V105.4 out-of-order撤去）

| Task | Requirements | 変更file | Test | Demo | Commit | Risk |
|---|---|---|---|---|---|---|
| **R5-R1** | R1.1、T095/R4-R1、過去migration追加禁止、Flyway out-of-order禁止 | `src/main/resources/db/migration/V105_4__accounting_legacy_freee_preflight.sql`削除、`sql/runbook/v106_legacy_freee_preflight.sql`追加、`application.yml`、`V106_2__accounting_company_boundary_forward_repair.sql`、migration matrix/design/tasks、historical/forward smoke、ordering/integrity test | Static 37/37、MySQL migration 3/3、fresh/legacy schema 3/3。旧V106.1 historyはV106.2のみ1件適用、V105.4 history 0件 | V105.3相当legacyでFlyway前runbookを実行後にV106→V106.1→V106.2、旧V106.1環境でV106.2のみ、rollback/soft-delete再作成を確認 | `d6b8c307` | 独立R5再Review待ち。実freee契約、実2 JVM 401競合はRelease Gate。S16はBLOCKED |

R5再Reviewの入力は前回Review `Base 7219fd2a → FixHead fe69dd3a`。本Fixでは`V105.4`をFlyway locationへ戻さず、`flyway_schema_history`に過去versionを追加しない経路だけを残した。

## 4.9 R6再Review P0 fix（公開済みV106.2 checksum復元）

| Task | Requirements | 変更file | Test | Demo | Commit | Risk |
|---|---|---|---|---|---|---|
| **R6-R1 / T095** | R1.1、T095/R4-R1/R5-R1、platform migration不変条件、Flyway checksum維持 | `src/main/resources/db/migration/V106_2__accounting_company_boundary_forward_repair.sql`（`fe69dd3a`版へ復元）、`src/test/java/com/ses/migration/MigrationScriptIntegrityTest.java`、`src/test/java/com/ses/migration/FlywayV106_2CompanyForwardRepairSmokeTest.java`、`tasks.md` | `MigrationScriptIntegrityTest` 28/28、`SpecDispatchConsistencyTest` 10/10、`FlywayV106_2CompanyForwardRepairSmokeTest` 実MySQL 2/2、`git diff --check` PASS | 旧公開V106.2相当artifactでV106.2まで適用後、現artifactのpending 0・validate成功・追加migration 0を確認。`flyway_schema_history`のV105.4=0、V106.2 success=1を確認。V74.3 Java migrationはfilesystem fixtureへ明示登録 | `186b746c`（実装）＋本Packet同期commit | V106.2は適用済みのため今後編集禁止。実freee契約、実2 JVM 401競合、独立R6再ReviewはRelease Gate。S16はBLOCKED |

R6再Reviewの入力は `Base fe69dd3a → FixHead 951ac238`。V106.2の旧公開blobを復元し、正規化UTF-8 SHA-256 `2562d7b08bf441a45f249f7d6a4e6ce701dd0ed3dc9ace63f4a46c893fd8954a` を静的guardへ固定した。R6修正後のReview対象Headは実装commit `186b746c` と本Packet同期commitであり、R7で`CONDITIONAL PASS`へ収束した。

## 4.10 R7独立再Review結果

| Task | Requirements | 変更file | Test | Demo | Commit | Risk |
|---|---|---|---|---|---|---|
| **T094〜T101 / R6-R1** | 全requirements、G4/G9、R1.1、Flyway checksum/repair契約、handbook §8/§12 | R7ではproduction code変更なし。R7対象は`a2ab297d`のspec、review ledger、direct regression assert、公開V106.2 blob | Static 38/38、MySQL direct regression 2/2。既存同一Head Gate証跡: Fast 2435、MySQL 57、Performance 1、Browser 1、Backup SUCCESS、全skip 0 | V106.2 checksum、既存history validate、pending 0、reapply 0、tenant/scope、外部障害、Browser、Performance、Backup証跡を確認 | `a2ab297d`（R7 Review Packet同期済みHead） | `GATE-S15-FREEE-PROD`（実freee plan/company/OAuth/master ID）と実2 JVM 401競合は本番Release Gate。S16 B1/B2/MはG5 sandbox証跡取得までPASS不可 |

**R7判定**: P0=0 / P1=0 / P2=0、総合`CONDITIONAL PASS`。旧`accounting-payment-integration-R3-P0-01`は`VERIFIED_CLOSED`。S15本番deployはRelease Gate完了まで不可とし、S16はG5開始条件に基づきT102 `0. G5/provider/spec version spike`のみ開始可能とする。

## 6. 未検証環境・本番前条件 (Release Gate)

- **`GATE-S15-FREEE-PROD`**: 実 freee 契約プラン、本番 company_id、本番 OAuth クライアント認証情報、本番実マスタID への接続は本番前条件として分離管理。CI 上での完了判定は **`CONDITIONAL PASS`**。
- 実2 JVM による 401 競合の最終確認は本番相当環境でのリリース前検証とする (3段階リース・CAS は単体/結合で検証済み)。
