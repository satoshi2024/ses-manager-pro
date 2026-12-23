# 機能スイッチ運用手順（7 単位: NF-01 / NF-03 / NF-04 / NF-07 保持・保全 / NF-10、子スイッチ 2 件を含む）

- 改訂（2026-12-16）: 画面「機能の開放」（`/feature-enablement`、`com.ses.featureenablement`）と緊急の総スイッチ `FEATURE_ENABLEMENT_ALLOWED` を
  撤去した。追加の機能は **全ての profile で設定ファイルの機能スイッチだけ** で開閉し、`application.yml` の既定は **全て ON**。V223 が menu と
  権限の行を消し、`t_feature_enablement_*` の表は残す（過去の記録。app は読み書きしない）。NF-02・NF-05・NF-06・NF-07 本人請求（DSAR）の
  機能も撤去済みで、本書の 2 章・4 章からそれらの行・節と、画面での開閉・設定・自動閉鎖の記述を外した（2026-12-17）。
- 状態: 本書は手順と条件の説明で、完了の記録ではない。本番の前提と各機能の準備の一覧は `deploy-runbook.md` §1.7。
- 位置づけ: **権限ではなく公開可否のゲート**。OFF の機能は管理者を含む全ロール・未認証利用者から 404 で遮断される（2 章）。
- 実装: `com.ses.config.feature`（`Feature`・`FeatureSwitchProperties`・`FeatureSwitches`・`FeatureSwitchFilter`）。NF-07 の保持・保全は
  `privacy.retention.enabled`（`PrivacyFeatureProperties`）をそのまま読む。
- 対象外: **NF-08**（外部送信は code の定数と prod の起動時検査で閉じたまま）、**NF-09**（常時有効）。

## 1. 機能スイッチ一覧

| 単位（`Feature`） | 親 | 設定キー / 環境変数 | 既定値（全 profile） |
|---|---|---|---|
| `NF01` ライフサイクル管理・退社ゲート | — | `app.features.nf01.enabled` / `FEATURE_NF01_ENABLED` | `true` |
| `NF01_DUAL_CONFIRMATION` 二者確認の提出・確認・差戻し（4.9） | `NF01` | `app.features.nf01-dual-confirmation.enabled` / `FEATURE_NF01_DUAL_CONFIRMATION_ENABLED` | `true` |
| `NF03` 資格・学習・スキルギャップ（4.6） | — | `app.features.nf03.enabled` / `FEATURE_NF03_ENABLED` | `true` |
| `NF03_CERTIFICATION_PII` 資格番号（`CERTIFICATION_PII`）の入力（4.6） | `NF03` | `app.features.nf03-certification-pii.enabled` / `FEATURE_NF03_CERTIFICATION_PII_ENABLED` | `true` |
| `NF04` 要員 PWA シェル（Service Worker・manifest。4.4） | — | `app.features.nf04.enabled` / `FEATURE_NF04_ENABLED` | `true` |
| `NF07_RETENTION` 保持・保全（policy 説明・catalog・hold。4.7） | — | `privacy.retention.enabled` / `PRIVACY_RETENTION_ENABLED` | `true` |
| `NF10` 定期管理レポート（4.5） | — | `app.features.nf10.enabled` / `FEATURE_NF10_ENABLED` | `true` |

- **子スイッチ**: 実効値は「親が ON かつ 子が ON」。親を OFF にすると子の値に関係なく子も OFF になる。
- **値**: `true` か `false`。Spring が真偽値と解釈できない値（`ture` 等）は bind に失敗し、起動しない。ECS の task definition では
  `validate-task-definition.ps1` が、7 つの名前の `environment` だけを、原文の `true`・`false` だけで受け付ける（secrets・他の綴り・
  `SPRING_APPLICATION_JSON` は拒否）。
- **反映**: 起動時に読む。変えた値は app の起動し直しで効く。
- **CloudFormation**: 30-app の template には個別のスイッチの parameter が無い（全て既定の ON で動く）。止める必要がある時の手順は
  `infra/aws/README.md` の 7.3。
- **test profile**（`src/test/resources/application-test.yml`）も全て `true`。OFF の遮断は `com.ses.config.feature` の試験が個別に確かめる。

## 2. 閉（OFF）時に止めるもの（適用範囲）

共通の応答仕様:

- 画面・API・静的入口は Servlet filter（`FeatureSwitchFilter`、Spring Security より前）で **404** にする。
  - `/api/**` は `CustomErrorController` の 404 と同じ `ApiResult` JSON（`{"code":404,"message":"お探しのページは存在しないか、移動された可能性があります。","data":null}`）。
  - 画面・静的ファイルは `sendError(404)` で統一エラーページ（`error.html`）を表示する。
  - 認証・CSRF・`MenuPermissionFilter` より前に止めるので、管理者でも未認証でも同じ応答になる（管理者も迂回できない）。（画面「機能の開放」は撤去したため、開閉の画面・API は無い）
  - 遮断応答には `Cache-Control: no-store`（`Pragma`・`Expires` も同様）を付け、開放後に古い 404 が残らないようにする。Security chain を通らない API 応答にも、Spring Security 既定と同じ `X-Content-Type-Options: nosniff`・`X-Frame-Options: DENY`・`X-XSS-Protection: 0`（HTTPS 時は `Strict-Transport-Security`）を付ける。
  - `%` エンコード・`;` 付き path・連続スラッシュ等の表記ゆれ、静的ファイルの大文字小文字・末尾 `/` の違いでも照合する。
- **「存在しない URL」との見分けやすさ（正確な説明）**:
  - **認証済み利用者**: 存在しない URL の 404（例: 既存 API root 配下の未定義 path）と、status・JSON 本文・主要な security header が同じになる（`FeatureSwitchServletContainerIntegrationTest` で検証）。なお、存在しない **API root**（例: `/api/xxx`）は既存の `MenuPermissionFilter` が 403 を返すため、比較対象は「既存 root 配下の未定義 path」である。
  - **未認証利用者**: 通常の URL は Spring Security により 302（画面は login へ誘導）／401（API）になるが、閉の機能の path だけは 404 になる。**この差は残る**（HTTP Basic 認証との順序および認証不要の静的入口を確実に遮断するため、認証前に判定する方式を選んでいる）。
  - その他の残差: Security chain を通らないため、通常応答で付くことがある CSRF cookie（`XSRF-TOKEN`）の発行等は行わない。
- サイドバーは `GlobalControllerAdvice` が `allowedMenus` から対象機能の menu key を除外する（管理者も同じ）。ログイン後の着地先（`/`）も閉の機能のメニューを選ばない。
- `@Scheduled` 入口は各 scheduler の先頭で `FeatureSwitches.allows(...)` を確認し、閉なら何もせず戻る（ShedLock の注釈は変更しない。閉の間も lock 行の取得・更新だけは行われる）。

| 開放単位 | 遮断する画面・API・静的入口 | 止める scheduler・worker | 隠すメニュー・埋込み表示 |
|---|---|---|---|
| `NF01` | `/lifecycle/**`、`/my/lifecycle/**`、`/api/lifecycle/**`、`/api/my/lifecycle/**` | `LifecycleSlaScheduler#runSlaCheck`（毎朝8時） | menu `lifecycle`・`myLifecycle`、要員詳細画面のライフサイクル欄、ログイン後の着地先 |
| `NF01_DUAL_CONFIRMATION` | **URL は遮断しない**（親 `NF01` の遮断表に属する）。`/api/lifecycle/tasks/{id}/dual-confirmation/**`・`/api/my/lifecycle/tasks/{id}/dual-confirmation/**` を `LifecycleDualConfirmationCoordinator` が 400（`error.lifecycle.dualConfirmationDisabled`）で拒否する（lock・書込みの前）。`DUAL_CONFIRMATION` を含むテンプレートの作成・改定・有効化も 400 で拒否する | なし | テンプレート画面の証跡種別「二者確認」、案件詳細・本人画面の二者確認モーダルと `lifecycle-dual.js`（「二者確認は現在無効です」と表示） |
| `NF03` | `/certification-learning-skill-gap/**`、`/my/certification-learning-skill-gap/**`、`/api/certification-learning-gap/**`、`/api/my/certification-learning-gap/**` | `CertificationExpiryNotificationScheduler#dispatchToday`（日次） | menu `certification-learning-skill-gap`・`myCertificationLearningGap` |
| `NF03_CERTIFICATION_PII` | **URL は遮断しない**。資格申請・再申請で資格番号が空欄でない要求を `EngineerCertificationServiceImpl` が書込み・lock・暗号化の前に 400（`certification.record.numberEntryDisabled`）で拒否する | なし | 本人画面（`/my/certification-learning-skill-gap`）の申請モーダルの資格番号入力欄、再申請ダイアログの資格番号入力 |
| `NF04` | `/service-worker.js`、`/manifest.webmanifest` のみ | なし（4.4 参照） | manifest リンク、Service Worker 登録（`common.js` が既存登録と shell cache を解除） |
| `NF07_RETENTION` | `/privacy/holds/**`、`/api/privacy/holds/**`、`/api/privacy/policies/**`、`/api/privacy/catalog`（filter と `PrivacyAccessGuard` が 404 にする。開でも `privacy.*` の権限（`role-admin`・`privacy-admin` の管理者。#1017）が要り、副入口 `HOLD_START`・`REL`・`REG` は各副入口の技術の条件が揃うまで閉じる） | なし（破壊的経路 D1〜D10 の hold gate と reconciler は閉でも動き、既存の hold を守る） | menu `privacy-retention` |
| `NF10` | `/management-reports/**`、`/api/management-reports/**` | `ManagementReportScheduler#dispatchDue`（毎分。claim・生成・配布を開始しない） | menu `management-report` |

手動実行・テスト用の service メソッド（`processSlaCheck`、`dispatch(asOf)` 等）はスイッチの対象外（本番画面・API の入口は上表の filter で止まる）。

NF-02（お問い合わせ窓口）・NF-05（外部連携）・NF-06（取込センター）・NF-07 本人請求（DSAR）は PR #695 で撤去した（2026-12-16）ため、上表に無い。

## 3. 開閉の手順

1. 止める機能（と、その子）の環境変数を `false` にした task definition の revision を作る（`validate-task-definition.ps1` で確かめる）。
2. app を起動し直す。止めた機能のメニュー・画面・API・定期の処理は 404 または停止になる。登録した data は消えない。
3. 戻す時は、その環境変数を消す（既定の `true` に戻る）か `true` にして、起動し直す。

- NF-07 の保持・保全を ON のまま本番で使う前に、Journal の datasource と privacy の管理者（`role-admin`・`privacy-admin`）1 名以上を用意する（4.7。2026-12-17 の利用者決定で1名で運用できる）。用意が無い間も起動は
  止めない（`PrivacyProductionConfigurationValidator` は WARN を出すだけ）が、保全の操作の一部は拒否される。
- DB の復元（PITR）では開閉は変わらない（開閉を DB に持たないため）。

## 4. 注意事項と機能ごとの条件

以前の本章にあった署名の種別・署名の組・有効期限・延長・署名者の役割は廃止し、画面「機能の開放」・自動閉鎖・定期の条件評価（`FeatureEnablementConditionScheduler`）も PR #695 で撤去した（2026-12-16。V223）。開閉は設定ファイルの機能スイッチ（既定 ON）だけで行い、条件が外れても自動では閉じない。各節の「企業が使い始める前に確かめること」は system が検査しないもの（一覧の正本は `deploy-runbook.md` §1.7 B）である。

### 4.1 共通

- **自動閉鎖は無い**: 画面「機能の開放」の撤去（PR #695、V223）に伴い、条件の不成立・親の閉鎖・総スイッチによる自動閉鎖（`AUTO_CLOSED`）、定期の条件評価と自動閉鎖の書込みの再試行を行う Scheduler（`FeatureEnablementConditionScheduler`。撤去済み）、緊急の総スイッチ `FEATURE_ENABLEMENT_ALLOWED` は無い。開閉は 3 章の手順（設定ファイルの機能スイッチ、既定 ON、再起動で反映）だけで行う。
- **全 scheduler 一括停止（`APP_SCHEDULING_ENABLED=false` / `app.scheduling.enabled=false`）**: 業務の `@Scheduled` が止まる。機能の開閉そのものは scheduler に依らないため、開閉の判定は止まらない。drain 以外の常態では `APP_SCHEDULING_ENABLED=true` で運用する。
- 機能スイッチは権限ではない。ON の後のアクセス制御は従来どおり `SecurityConfig`・`MenuPermissionFilter`・action 権限で行う。
- 404 遮断は Spring Security より前で行うため、監査ログ（`ApiAuditFilter`）には記録されない（調査時は `logging.level.com.ses.config.feature=DEBUG`）。開閉の変更は設定ファイルと配備の記録で追う（`t_feature_enablement_*` の表は残るが app は読み書きしない）。
- OFF の間も、prod 起動時の必須 secret 検査（`PWA_CONTEXT_SECRET`、資格番号の暗号鍵 `CERTIFICATION_NUMBER_CRYPTO_*` 等。`deploy-runbook.md` §1.0 の 1〜26）は変わらない。OFF を理由に secret 供給を省略できない。
- OFF→ON の補完は保証しない。OFF の期間中に到来した期限・閾値を ON の後にさかのぼって処理するかは各機能の既存ロジックに従う。

### 4.2 NF-01（`NF01`）

- **企業が使い始める前に確かめること**: staging での動作（lifecycle runbook §6.4・§6.6）、公開前の read-only preflight（`scripts/nf01-readonly-preflight.ps1`）と 4.9.1 の確認 SQL の (1)・(2)（0件）、権限の設定を変える配備の運用（`deploy-runbook.md` §1.8）。
- 承認画面（`/approval`・`/api/approval/**`）は NF-01 の入口ではないため、開の期間中に起票されたライフサイクル例外承認の未決分は、閉の間も承認画面から決裁でき、決裁時にライフサイクル task へ反映される（`ApprovalSlaScheduler` も動く）。閉じる前に未決の承認依頼を確認するか、決裁を保留する運用にすること。
- 資産返却（NF-09）は NF-09 側の常時有効機能であり、`NF01` では止めない。ライフサイクル SLA 監視は開放後の実行日を基準に判定する。
- 入社・退社は system の中の変更だけで行い、外部のアカウント（外部 provider）とは接続しない（2026-12-17 利用者決定、#697）。本番は `external-account.provider: none`（`EXTERNAL_ACCOUNT_PROVIDER` 未設定時の既定）のままとし、退社の完了では外部アカウントを「手動確認待ち」（`REVOKE_MANUAL_PENDING`）として登録するだけで送信・再試行・警報を繰り返さない。担当者が外部のサービスで手で止めた後、外部アカウント画面（`asset/accounts.html`）または `POST /api/external-accounts/{id}/confirm-revoke` で確認結果を記録する。退社しても data は削除せず、要員は `status` を変えずに退社済み（`t_engineer.resigned_at` に退社完了日。V224）となり、既定で要員一覧・検索・マッチング・KPI・離職リスク・通知・一括操作から外れる。管理者・人事は要員一覧の「退社済みを表示」で退社済みの要員と過去の記録（契約・精算・資格・手続きの案件）を見られる。紐付けの解除では記録を消さず履歴（`t_engineer_account_link_history`）へ移し、復職で同じ要員を再び紐付けられる。

### 4.3 NF-02（撤去済み）

お問い合わせ窓口（NF-02）は PR #695 で撤去した（2026-12-16）。顧客ポータルの問い合わせの公開範囲設定も無い。

### 4.4 NF-04（`NF04`）

- **条件**: 固有の条件は無い。公開は 2026-12-17 に利用者が決定し、受入れは利用者の結合試験で行う（結果は記録の様式へ。`mobile-pwa-self-service/integration-test-guide.md`・`real-device-browser-acceptance-template.md` S-01〜S-19）。**企業が確かめること**: 利用者への案内、単一 instance / sticky session、端末内 30 日保存の扱い（P3-13）、B-NF04-4・P1-N4-1 案 A・P1-W309-1 (a) の残余。
- `NF04` の閉で止まるのは **PWA shell（`/service-worker.js`・`/manifest.webmanifest` と manifest リンク・SW 登録）だけ** である（閉の間は `common.js` が既存の SW 登録と `ses-pwa-shell-*` cache を解除し、オフライン中に画面を開き直せない）。
- **次は `NF04` が閉でも止めない（初回配備から常時有効。受入れは利用者の結合試験で、開の状態でまとめて確認する）**:
  - 要員の日次入力の保存経路（`/api/my/pwa/{attendance,timesheet,expenses,change-requests}`、`/api/my/session-context`、`/js/pwa-queue.js`）。
  - ロック済み下書きの復元（`/offline.html` → `/api/my/pwa/restore/{reauthenticate,confirm}`。ローカルパスワードで login した session のみ有効で、本番の OIDC session では入口を隠して 403 で拒否する）。
  - server 側の idempotency ledger 清掃（`PwaClientMutationCleanupScheduler`）と session 破棄時の復元失効処理（`PwaRestoreSessionListener`）。

### 4.5 NF-10（`NF10`）

- **条件**: 固有の条件は無い。scheduler の有効化は 2026-12-17 に利用者が決定した。通常運用（Steady）では `APP_SCHEDULING_ENABLED=true` にする（CloudFormation の `SchedulerEnabled` の既定は `true`。初回起動（Bootstrap）は `false` のまま）。有効にする順番は `deploy-runbook.md` §4（§5.5 → §4.7 の 1〜4 → `APP_SCHEDULING_ENABLED=true` で再起動）。`NF10` が ON で scheduler が OFF の起動では、起動時に WARN `NF10_SCHEDULER_DISABLED` が 1 行出る（起動は止めない）。有効にするまで定期配布は動かない。scheduler は NF10 だけのものではなく、backup の静止・文書の保存期限・履歴書の清掃・外部アカウントの失効など全ての定期の処理を一緒に動かす。
- **企業が開く前に決める・確かめること**: 確定版の配布の相手（§14.4）、「12回」の連続失敗（lease 期限超過の引き継ぎを含む）の数え方と所要時間の見込み（30分 lease との関係、§14.2）、`RETRY_EXHAUSTED_DISABLED` の業務側の連絡先と対応の手順、alert rule の閾値・評価窓・重要度・通知経路（§10.6）、NTP 同期と許容する本 node・DB 時刻差（`ses_report_schedule_clock_skew_seconds`、§11 P2-2）、tenant timezone を変える時の手順（§11 P2-3）、排水・検出 SQL・復旧の手順（§10.1〜§10.4）。
- 閉で止まるのは画面・API・`dispatchDue` である。閉じる時点で既に通知 outbox へ投入済みの配信通知は `NotificationOutboxScheduler` により送信され得るため、即時停止が要る場合は閉じる前に該当配信を取り消すこと。再開後の溜まった schedule は既存の `next_run_at` 計算に従う。

### 4.6 NF-03（`NF03`）と資格番号の子単位（`NF03_CERTIFICATION_PII`）

- **`NF03` 本体**: 固有の条件は無い。資格期限通知は実行日基準で閾値を判定するため、閉の期間中に到来した閾値の通知は開放後に送られない場合がある。
- **`NF03_CERTIFICATION_PII`**: 条件は親 `NF03` が開いていること。資格番号・証憑の保存期間は5年（2026-12-17 の利用者決定。#698）。証憑は起算日（`transaction_date`）から5年（`m_document_type`、V225。既存の確定済み証憑も算出し直し、legal hold 中と処分済みは変えない。算出し直す件数は環境ごとに異なり新規導入では0件で、V225 の注釈の SQL で適用前に数えられる）。資格番号は記録が使われなくなった日（`CANCELLED`・`SUPERSEDED` になった日、`expires_on` を過ぎた日、退社日（`t_engineer.resigned_at`）と完了した退社案件の完了日の最も早い日）から設定 `certification.number-retention-years`（既定5）年で、定期処理が暗号文・鍵 version・形式・mask の4列だけを消す（記録の行・資格名・取得日・event 履歴は残る。NF07 保全 hold 中は消さない（D19）。定期実行には `APP_SCHEDULING_ENABLED=true` が要る）。保存期間の破棄は子単位の開閉に依存せず、閉じても保存済みの番号の期限は進む。
- 子が閉の間も資格申請・取得日・有効期限・証憑 upload・HR 確認・学習計画・skill gap は使え、止まるのは本人の申請・再申請での資格番号の入力だけである（API に資格番号を付けて送ると 400 `certification.record.numberEntryDisabled`）。閉へ戻しても保存済みの暗号文は消えず、`certification.pii.view` 権限者は復号表示できる。資格番号の暗号鍵（`CERTIFICATION_NUMBER_CRYPTO_*`）は閉でも prod 起動時に必須である。

### 4.7 NF-07（`NF07_RETENTION`・副入口 3 件。本人請求（DSAR）は撤去済み）

計画: `.kiro/specs/privacy-retention-dsar/production-bridge-phased-plan.md`。`NF07_RETENTION` は機能スイッチ `PRIVACY_RETENTION_ENABLED`（既定 ON）で開閉する。本人請求（DSAR）は PR #695 で撤去した（2026-12-16。V222）。

#### 4.7.1 閉のときの応答と常時動く保護

- 登録済みの入口（`/privacy/holds/**`・`/api/privacy/holds/**`・`/api/privacy/policies/**`・`/api/privacy/catalog`）は `FeatureSwitchFilter` と `PrivacyAccessGuard` が同じ本文の 404 にする。遮断表に無い `/api/privacy/<x>` は privacy の権限が無い利用者（非管理者・緊急の口座・group 未割当の管理者）が 403、`role-admin`・`privacy-admin` の管理者が Spring の 404 になる。
- 開閉に関係なく、prod の起動時には `ProductionSecurityConfigurationValidator` が「`'*'` を持つ group（`privacy-admin`・`role-admin` 以外）に `privacy.*` の拒否行がある」ことを常に検査し、破壊的経路（D1〜D10）の `PrivacyHoldPathGuard` は掛けた hold を守り続ける。

#### 4.7.2 副入口と起動時の検査（prod でも起動は止めない）

- **`NF07_RETENTION` の鍵**: 配備設定の Journal 接続 4 項目（`PRIVACY_JOURNAL_DATASOURCE_URL`・`_USERNAME`・`_PASSWORD`・`PRIVACY_JOURNAL_JOURNALID`）。
- **`NF07_RETENTION` の副入口（開放単位とは独立に要求ごとに判定。不足しても `NF07_RETENTION` 自体は閉じず、その副入口だけが閉じる。どの副入口も `NF07_RETENTION` が ON であることが前提）**:
  - `HOLD_START`（hold 開始）: Journal の開放の条件の結果が appender の権限で適合し、配備の設定 `privacy.hold.allowed-target-types`・`privacy.clock.max-skew` が有効。設定の不足は 409 `error.privacy.decisionUnknown`、Journal に書けない時は 503 `error.privacy.journalUnavailable`。
  - `REL`（hold 解除 `POST /api/privacy/holds/{holdId}/release`）: prod の verifier と、有効な trust 文書（既定は ISSUER と APPROVER の両方の役割を持つ anchor 1件が `ACTIVE`。二人の確認を求める設定 `PRIVACY_TWO_PERSON_RULE_ENABLED=true` では発行者と承認者の anchor が異なる authority・主体・鍵で `ACTIVE`。4.7.5）。不足時は 404。
  - `REG`（policy 登録・有効化 `POST /api/privacy/policies` 等）: prod の verifier と、有効な trust 文書（4.7.5）。不足時は 404。
  - **副入口の回復の規則（D-4 の例外。3 件とも利用者が確認した: `REL`・`REG` は 2026-11-23、`HOLD_START` は 2026-11-28。要件 §2 の D-10）**: 副入口は DB の開放状態を持たず、開く・閉じる操作の単位でもない。**技術の条件が戻れば、管理者の操作なしに自動で使えるようになる**。`NF07_RETENTION` 自体を OFF にした時は、機能スイッチを戻して再起動する（4.1）。trust 文書・設定の**構造的な不足**（起動時の検査の timeout を含む）は自動では戻らず、直した後に再起動が要る（4.7.5）。副入口の閉鎖と再開は WARN と通知に出る（`t_feature_enablement_*` への履歴の追記は撤去した）。
- **起動時の検査 `PrivacyProductionConfigurationValidator`**（不足があっても WARN を出すだけで **prod でも起動を止めない**。自動閉鎖は無い）:

| # | 条件 | 欠けたときの違反コード（例） |
|---|---|---|
| 2 | `privacy-admin`・`role-admin` の group の少なくとも 1 つが有効・未削除で `privacy.*` を許可し、`'*'`・`privacy.` 接頭辞の拒否行を持たない | `privacyAdminGroup.notGrantingPrivacy` |
| 3 | privacy の有効な管理者（`privacy.*` の許可行を持つ `privacy-admin`・`role-admin` の所属者。#1017。OIDC の方式は OIDC でログインできる管理者、LOCAL の方式はパスワードを持ち初回の設定を終えた管理者で `admin` を除く。ENT-AUTH-F1。break-glass 口座と `'*'`/`privacy.` 拒否 group 所属者を除く。一時的なアカウントロック中も数える）が **1 名以上**（2026-12-17 の利用者決定。日常の管理者 2 名以上の規則は別）。`AdministratorContinuityGuard` は `NF07_RETENTION` が開いている間だけ、最後の1名を外して 0 名になる変更を拒否する（変更の対象に管理者がいる時だけ判定する。状態表を読めなければ 409 で拒否） | `privacyAdmins.insufficient[current=0;required=1]` / `privacyAdmins.oidcProviderUnavailable` |
| 4 | `privacy-admin`・`role-admin` 以外の有効な group が `privacy.` 接頭辞の許可行を持たない | `privacyAllow.outsidePrivacyAdmin[<group key>;…]` |
| 6 | 保持・保全: Journal の条件（`PrivacyJournalStartupVerifier.enablementResult`、appender 権限）が適合 | `journal.notConfigured` / `journal.privilege.missing:pj_head.INSERT` / `journal.unreachable`（評価できない類） |

- **監視**: 条件が外れても自動では閉じない。副入口は WARN `errorCode=FEATURE_SUBGATE_<CLOSED|OPENED>`。

#### 4.7.3 決定 ID 束縛の digest（廃止）

以前の組 `NF07_DECISION_BINDING`（D-01・D-06・D-09）の digest の正規形・golden vector と、`privacy.approval.*` の設定は、ENT-FE-C3 で廃止した（`PrivacyDecisionBinding` は無い）。dev・test（`source=properties`）で読む設定は `privacy.retention.enabled` である。本人請求（DSAR）の設定（`privacy.dsar.*`）は撤去した。既にある hold の Journal の event の検証（request_hash の V1 と V2 の混在）は変えていない。

#### 4.7.4 使い始める前の手順と privacy の管理者の確認 SQL

1. **privacy の管理者の確認**（1 名以上が条件。日常の管理者は既定の `role-admin` のままで使えるため、割当ての変更は要らない（V241、#1017）。`privacy-admin` の割当・解除には今までどおり監査 `PRIVACY_ADMIN_GROUP_CHANGED` と通知が付く）:
   ```sql
   SELECT COUNT(DISTINCT u.id) FROM t_user_permission_group upg
     JOIN m_permission_group pg ON pg.id = upg.group_id
     JOIN sys_user u ON u.id = upg.user_id
    WHERE upg.tenant_id = :tenant AND upg.deleted_flag = 0
      AND pg.tenant_id = :tenant AND pg.group_key IN ('privacy-admin', 'role-admin') AND pg.enabled = 1 AND pg.deleted_flag = 0
      AND EXISTS (SELECT 1 FROM t_permission_group_action a
                   WHERE a.tenant_id = :tenant AND a.group_id = pg.id AND a.action_key = 'privacy.*'
                     AND a.deny_flag = 0 AND a.deleted_flag = 0)
      AND u.tenant_id = :tenant AND u.role = '管理者' AND u.status = 1 AND u.deleted_flag = 0
      AND LOWER(TRIM(u.username)) NOT IN (:bg1, :bg2)
      AND EXISTS (SELECT 1 FROM t_user_external_identity x
                    JOIN m_identity_provider p ON p.id = x.provider_id
                   WHERE x.tenant_id = :tenant AND x.user_id = u.id AND x.review_status = 'APPROVED'
                     AND x.deleted_flag = 0 AND p.tenant_id = :tenant AND p.issuer_uri = :issuer
                     AND p.provider_type = 'OIDC' AND p.enabled = 1 AND p.deleted_flag = 0)
      AND NOT EXISTS (SELECT 1 FROM t_user_permission_group o
                        JOIN m_permission_group og ON og.id = o.group_id
                        JOIN t_permission_group_action d ON d.group_id = og.id
                       WHERE o.tenant_id = :tenant AND o.user_id = u.id AND o.deleted_flag = 0
                         AND og.tenant_id = :tenant AND og.enabled = 1 AND og.deleted_flag = 0
                         AND d.tenant_id = :tenant AND d.deny_flag = 1 AND d.deleted_flag = 0
                         AND (d.action_key = '*' OR d.action_key LIKE 'privacy.%'));
   ```
   結果が **1 以上**であれば人数の条件を満たす（確認 SQL の `>= 1`。0 なら起動時に WARN が出る）。
2. **Journal の接続**: `PRIVACY_JOURNAL_*` を `nf07_journal_appender` で設定して起動し、`[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）` を確認する（`deploy-runbook.md` §3.6）。
3. **開閉**: `NF07_RETENTION` は機能スイッチ `PRIVACY_RETENTION_ENABLED`（既定 ON）で開閉し、変えた値は再起動で反映する。使い始める前に、個人情報の管理者の人数・有効な保存期間の規則の件数・副入口の状態を確かめる。

#### 4.7.5 policy の登録・有効化（副入口 `REG`）と trust 文書（`REL`・`REG` 共用）

- **副入口 `REG`（`POST /api/privacy/policies`・`/{id}/activate`・`/{id}/withdraw`）**: `NF07_RETENTION` が開いており、trust 文書に授権 tenant を含む有効期間内の Ed25519 `ACTIVE` anchor が 1 件以上ある間だけ開く（不足時は 404。副入口は開く・閉じる操作の単位ではないため、条件が揃った時点から使える。4.7.2 の回復の規則）。登録する人と有効にする人は同じ privacy の管理者でよい（既定。二人の確認を求める設定 `PRIVACY_TWO_PERSON_RULE_ENABLED=true` では別の人が必要で、system が同じ人を 403 `error.privacy.policyActivationSeparation` で拒む。envelope の申請者と承認者も同じ設定に従う）。
- **二人の確認の設定（`PRIVACY_TWO_PERSON_RULE_ENABLED`。機能スイッチではない）**: 既定 `false` は、保存期間の規則の登録者と有効化者・envelope の申請者と承認者・hold 解除の要求者・発行者・承認者（開始者との分離を含む）が同じ人でもよい（1名運用。2026-12-17 の利用者決定）。`true` にすると従来の別人が必要な規則に戻る。task definition では `environment` に原文の `true`・`false` だけを置ける（`validate-task-definition.ps1`）。本人請求（DSAR）の二人の確認と24時間の冷却には効かない。
- **trust 文書（`PRIVACY_TRUST_KMS_ANCHOR_FILE`・`PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE`・任意 `PRIVACY_TRUST_KMS_RELOAD_INTERVAL`）**: EFS の読取り専用 mount（例: `/app/privacy-trust`、`deploy-runbook.md` §1.6 の 11・§4.6。mount 先に `/`・`/app`（完全一致）と、`/app/config`・`/app/uploads` とその下は使えない。`validate-task-definition.ps1` は app の container の全ての mount について、`/`・`/app` への mount（完全一致。`/app` の下の他の path には mount してよく、uploads は `/app/uploads` に mount する）、`/app/config` とその下への mount、`//`・`/./`・`/../` を含む `containerPath`、`workingDirectory` の設定も FAIL にする）に置く。設定・文書の構造的不備は起動時に ERROR `NF07_TRUST_STRUCTURE_INVALID` を出して副入口 `REL`・`REG` だけを閉じ、**prod の起動自体は止めない**（FE-C04。成否の変化は WARN と通知に出る）。**構造的な不足（起動時の検査が 20 秒で終わらない `trust.kms.document.timeout` を含む）は起動時にだけ検査するため、設定・文書を直した後に再起動するまで副入口は閉じたまま**である（`PrivacyTrustStartupValidator`）。再起動なしで戻るのは時間要因（鮮度の上限・有効な anchor の有無）と実行中の読取りの失敗だけ。順序は「trust 文書を EFS に置く → `PRIVACY_TRUST_KMS_ANCHOR_FILE`・`PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE` を設定して再起動する」（`deploy-runbook.md` §4.6）。

### 4.8 NF-06（撤去済み）

取込センター（NF-06）は PR #695 で撤去した（2026-12-16）。仕様書フォルダも削除した。

### 4.9 NF-01 の子単位: 二者確認（`NF01_DUAL_CONFIRMATION`）

- 親 `NF01` が OFF の間は使えない。証跡種別が許可値の外の行が 0 件であることを下の SQL (1)・(2) で確かめる（自動閉鎖は無い）。**企業が使い始める前に決める・確かめること**: comment 2 列の保存期間・見せる範囲・営業代理提出時の差戻し理由の伝え方、break-glass の incident の間の扱い、`deploy-runbook.md` §1.7.1 の手動確認 9 項目。prod では旧い `FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF` を置くと起動しない。
- **OFF にする時の注意**: OFF にしても、ON の間に作った有効な `DUAL_CONFIRMATION` テンプレートは残る。OFF の間は該当テンプレートを無効化するか、`DUAL_CONFIRMATION` を含まない版へ改定すること（下の SQL (3) で確認）。

#### 4.9.1 証跡種別の確認 SQL（DDL なし）

```sql
-- (1) テンプレートのタスク定義で、許可値一覧の外にある証跡種別（0件であること）
SELECT t.id AS template_id, t.template_type, t.version_no, t.status,
       tt.id AS template_task_id, tt.task_code, tt.evidence_type, HEX(tt.evidence_type) AS evidence_type_hex
  FROM m_lifecycle_template_task tt
  JOIN m_lifecycle_template t ON t.id = tt.template_id
 WHERE tt.deleted_flag = 0 AND t.deleted_flag = 0
   AND CAST(tt.evidence_type AS BINARY) NOT IN
       ('NONE', 'COMMENT', 'SELF_DECLARATION', 'DOCUMENT_LINK', 'SYSTEM_CHECK', 'DUAL_CONFIRMATION');

-- (2) 案件のタスクで、許可値一覧の外にある証跡種別（0件であること）
SELECT id AS task_id, case_id, task_code, status, evidence_type, HEX(evidence_type) AS evidence_type_hex
  FROM t_lifecycle_task
 WHERE deleted_flag = 0
   AND CAST(evidence_type AS BINARY) NOT IN
       ('NONE', 'COMMENT', 'SELF_DECLARATION', 'DOCUMENT_LINK', 'SYSTEM_CHECK', 'DUAL_CONFIRMATION');

-- (3) 子が閉の間に有効なまま残っている DUAL テンプレート（閉の間は0件にする）
SELECT t.id AS template_id, t.template_type, t.version_no, t.valid_from, t.valid_to
  FROM m_lifecycle_template t
 WHERE t.deleted_flag = 0 AND t.status = 'ACTIVE'
   AND EXISTS (SELECT 1 FROM m_lifecycle_template_task tt
                WHERE tt.template_id = t.id AND tt.deleted_flag = 0
                  AND CAST(tt.evidence_type AS BINARY) = 'DUAL_CONFIRMATION');
```

## 5. 新しい入口・単位を追加するとき

1. 既存の単位へ入口を足す場合: `Feature` の該当単位へ画面 prefix・API prefix・静的 path・menu key を追加し、`FeatureSwitchRouteCoverageTest` の
   対象（`@Scheduled` は `GATED_SCHEDULERS` 等）を更新する。
2. 新しい単位を足す場合: `Feature`・`FeatureSwitchProperties`・`application.yml`・`application-test.yml` に定義を足し、
   `validate-task-definition.ps1` の `$featureSwitchNames`、本書の 1 章、`docs/delivery/admin-guide.md` の 6.1 の表を更新する。
3. 検出の限界: NF service package を経由せず mapper・entity だけに依存する入口、`@EventListener`・`HttpSessionListener`・outbox の type 別処理、
   既存画面の JS から新たに NF API を呼ぶ箇所は自動検出できないため、レビューで確かめる。

## 6. 検証テスト

| テスト | 実行環境 | 内容 |
|---|---|---|
| `FeatureSwitchDefaultsTest` | Docker不要 | 既定の全て ON、環境変数・設定キーでの OFF、親子の AND、不正な真偽値の bind 失敗、`application-prod.yml` が上書きしないこと |
| `FeatureSwitchFilterTest` / `FeatureSwitchMenuAndViewTest` / `FeatureSwitchSchedulerGateTest` / `FeatureSwitchRouteCoverageTest` / `FeatureSwitchChildTemplateRenderingTest` / `FeatureSwitchRuntimeConditionTest` | Docker不要 | 404 遮断・メニュー非表示・定期の処理の停止・入口の網羅・子単位の描画 |
| `FeatureSwitchServletContainerIntegrationTest` | Docker不要・実Tomcat | 実 Servlet container 上での未認証/管理者 404 同一性・header・filter 順 |
| `ProductionTaskDefinitionTemplateTest` | Docker不要 | task definition の雛形がスイッチを置かないこと、validator が 7 つの名前と退役した名前を扱うこと |
| `AdminGuideTest` | Docker不要 | 管理者の手順書の 6.1 の表が `Feature` と環境変数に一致すること |
| `FeatureEnablementSchemaContractTest` | Docker不要 | 残した `t_feature_enablement_*` の表の H2 schema と V203 の契約 |
