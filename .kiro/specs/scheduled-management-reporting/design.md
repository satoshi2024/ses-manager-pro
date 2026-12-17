# 承認済み設計（NF-10 / DG-10）

## 1. 目標アーキテクチャ

`template/version → run → section snapshot → DocumentService → notification outbox / link delivery` の流れで実装する。report adapter は既存の正本 service/DTO を呼び、集計式を持たない。scheduler は session/request に依存せず、保存済みの system principal、`Asia/Tokyo`、scope owner、as-of context を明示して実行する。

実装対象テーブルは `m_report_template`、`m_report_template_version`、`m_report_schedule`、`t_report_run`、`t_report_section_snapshot`、`t_report_section_attempt`、`t_report_delivery`。snapshot/documentは7年間保持する。通常retryは同一runのsection snapshotを一意制約で再利用し、明示的な再生成だけ新run/versionを作る。sectionの各試行は `t_report_section_attempt` へappend-onlyで記録し、同じsnapshot行の更新で過去の失敗証跡を失わない。DDLは `V113__scheduled_management_report_audit.sql` で追加する。

## 2. section adapter の責務

| adapter | 呼び出す正本 | 禁止事項 | snapshot に残す識別子 |
|---|---|---|---|
| Revenue adapter | `DashboardService` + `MonthlyRevenueCalcService` / dashboard DTO | 売上・粗利の式の再実装、現在 DB 値で旧 run を再生成 | service class、DTO、対象 month、source rows/hash |
| Utilization adapter | `UtilizationCalcService` / `UtilizationForecastService` | Bench/稼働率の別式、session の自己 scope | month、actual/forecast、contract as-of、scope hash |
| CashFlow adapter | `CashFlowForecastService` | scopeを全社/許可組織以外へ拡張、money の double 化、managerへ全社設定値を混在 | from、months、opening-balance source、reconciliation as-of、scope |
| Management accounting adapter | `ManagementAccountingService` | `MonthlyAccountingDimension` の snapshot を current org で上書き | month、actual/forecast source、dimension version |
| Sales performance adapter | `SalesPerformanceService` + `MonthlyRevenueCalcService` | commission/win rate の再計算、session self の利用 | month、rule config version、unattributed row |
| AR adapter | `InvoiceService.aging(asOf)` | aging bucket の再実装、scope 外 customer の列挙 | asOf、scope query hash、bucket version |
| ServiceDesk adapter | 未存在 | NF-02 PASS前の推定値・仮section | 実装対象外 |

## 3. 不変性・時刻・スコープ

### 3.1 time / as-of decision table

| 対象 | business time | as-of / cutoff | 承認済み規則 |
|---|---|---|---|
| 月次 section | tenant timezone の月初〜月末（両端含む） | monthly closing 状態と確定 work record | 速報/確定の表示、closedThrough を保存 |
| forecast | 生成時点の pipeline/contract view | `generatedAt` と forecast source cutoff | forecast を actual と別系列で保存 |
| AR | tenant timezone の明示日 | invoice/payment の as-of | overdue bucket を asOf 固定 |
| schedule | scheduler firing instant を UTC で受け、tenant timezone に変換 | 保存済み schedule version | DST/月末境界を test |

`AccountingTimezoneResolver` と `AccountingTenantContextHolder` を利用し、ハードコードした `Asia/Tokyo` を report ロジックへ埋め込まない。context は try-finally で解除する。

### 3.2 subject × operation × visibility decision table

recipient previewのscope判定は、配布対象がreportの全データを参照可能であることを要求する。すなわち、マネージャーreportでは保存済みowner scopeがrecipientの現在scopeの部分集合でなければならず、全社reportは管理者recipientだけを許可する。現在scopeの縮小、role変更、組織異動、再認証失敗、link期限切れはdownloadをdenyする。`MANAGEMENT_REPORT` documentは汎用Document download APIからもdenyし、delivery token経路だけがdownload bytesを返す。

再認証はdelivery共通の`reauthenticated_at`を認可根拠にしない。成功したpassword確認後、server-side sessionへtenant/user/delivery/current recipient-scope hash/10分expiryを持つgrantを保存し、現在のSpring `Authentication` instanceとsession IDにも束縛する。session rotation/logout、別session、tenant/user/delivery/scope差異、authentication instanceまたはauthority変更、期限切れはfail-closedとし再認証を要求する。認証sessionがserialization/replicationで復元されてgrant内のauthentication instanceと一致しない場合も、安全側で再認証を要求する。各downloadではdeliveryとlink/token、recipient、現時点のrole/organization scope、scope hash、document snapshot/access policyを引き続き再検証し、`reauthenticated_at`は監査時刻としてのみ保持する。

| subject | operation | visibility owner | 承認済み制御 |
|---|---|---|---|
| report template/version | create/update/publish | 管理者/マネージャーの承認済み scope | version CAS、変更監査 |
| run/snapshot | generate/view/regenerate | run に固定した scope owner | current user/DB 値で再解決しない |
| document | download/open | document scope + recipient scope | `DocumentService`、CLEAN、link expiry/re-auth |
| delivery | enqueue/retry/replay | delivery recipient と保存済み scope | preview、idempotency、DLQ manual authorization |
| notification | list/open | recipient-specific scope | recipient notification に暗黙の組織 scope を足さない |

### 3.3 state / competition decision table

| 対象 | 承認済み状態 | 競合制御 |
|---|---|---|
| schedule/run | due、claimed、running、succeeded、partial、failed、retryable | ShedLock、run unique key、state CAS。partial/failedはdelivery不可 |
| section | pending、succeeded、stale、failed | section key unique、attempt audit |
| generation | pending、generating、generated、failed、retrying | idempotency key + content/source hash。同一runのsnapshot重複不可。section attemptはappend-only |
| delivery | pending、processing、enqueued、sent、retry、failed/DLQ | outbox claim、dedupe、manual replay authorization。outbox dispatch結果をdeliveryへ同期 |

## 4. 承認済みの実装判断

1. report利用者は管理者/マネージャー。管理者は全社、マネージャーは許可された組織scope。schedule有効化は管理者のみ。
2. 対象は月次。timezoneは`Asia/Tokyo`。速報は未締め＋dataAsOf/freshness、確定版は月次締め完了後のみ。
3. snapshot/document保持は7年。過去runはimmutable。template・現在DB・現在権限の変更で過去runを変化させない。
4. 通常generation retryは同一run・同一snapshot、明示的再生成は新version。section一つでも失敗したrunは`PARTIAL`/`FAILED`として配布停止。
5. recipient previewを生成前に必須とし、generation/downloadの両方でscope検証。権限喪失、組織異動、link期限切れはdownload拒否、download時は再認証。
6. deliveryはnotification outbox経由のアプリ内通知＋期限付きlink。メール添付なし。PDF/XLSX/CSVは同一snapshotから生成。
7. ServiceDesk/SLAはNF-02 PASSまで対象外。report独自SQL・集計式・丸めは禁止。
8. Cash Flowは管理者の全社reportだけが全社設定値を参照し、マネージャーreportは保存scope内の実データへ限定する。

9. documentのpreview/downloadはrun直結の公開経路を持たず、recipient deliveryのtoken、期限、再認証、現在scopeを通過するdelivery経路だけを使用する。通知発行直後は `ENQUEUED` とし、outbox dispatcherの成功・retry・DLQ結果をdeliveryへ同期する。

### 3.4 delivery トランザクションの処理順序（remediation）

| 段階 | 境界 | 内容 |
|---|---|---|
| 1 | 短TXまたは読取のみ | run状態確認、recipient preview、previewHash検証（ユーザー経路） |
| 2 | TX外（`REQUIRES_NEW`） | PDF/XLSX/CSV生成とDocumentService登録（`ReportDeliveryDocumentRegistrar`） |
| 3 | 短TX（`ReportDeliveryIssueService`） | delivery行のPROCESSING→outbox登録→ENQUEUED/RETRY/FAILED を同一TXでcommit/rollback |
| 4 | TX外 | download stream / 非PDF on-demand生成 |
| 5 | 短TX | `markDownloaded` のみ |

ユーザー配布は `deliverUser(runId, requiredPreviewHash)`。schedulerは `deliverScheduled(runId, ReportScheduledDeliveryContext)` で明示system principalを渡し、null previewHashをsystem権限の代替に使わない。

F1は承認Base `origin/main@455fc92e3aa259d2a93f25c6a545ca6c6af835bc`へ統合済みの専用branchで、最新migration番号、V1/H2 schema、MySQL smoke、shape testをそろえて開始する。

## 現在の運用（2026-12-17 利用者決定、#700・#705）

- scheduler の有効化は 2026-12-17 に利用者が決定した。通常運用（Steady）では `APP_SCHEDULING_ENABLED=true` にする（CloudFormation の `SchedulerEnabled` の既定は `true`）。初回起動（Bootstrap）は `false` のままで、有効にする順番は `deploy-runbook.md` §4（§5.5 → §4.7 の 1〜4（backup の書込み静止の instance の行・定期 backup の再開・最初の ONLINE checkpoint が VALID）→ `APP_SCHEDULING_ENABLED=true` で再起動）に従う。単一 instance の前提（SRE-5）は変えない。
- `NF10` が ON で scheduler が OFF の起動では、起動時に WARN `NF10_SCHEDULER_DISABLED` が 1 行出る（起動は止めない）。
- scheduler を有効にすると NF10 以外の定期の処理（backup の静止・文書の保存期限・履歴書の清掃・外部アカウントの失効など）も一緒に動く。`APP_SCHEDULING_ENABLED` は NF10 だけのスイッチではない。
- 未決の運用の値（alert の閾値・通知先、`RETRY_EXHAUSTED_DISABLED` の連絡先、NTP の許容時刻差、tenant timezone を変える時の手順等）は `scheduler-claim-fence-plan.md` §16 に整理した。既定の値で動くものは既定で動き、決めないと scheduler が動かないものは無い（alert が無い間、失敗は log と metric でだけ見える）。
