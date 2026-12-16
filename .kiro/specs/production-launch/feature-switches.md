# 機能スイッチ運用手順（7 単位: NF-01 / NF-03 / NF-04 / NF-07 保持・保全 / NF-10、子スイッチ 2 件を含む）

- 改訂（2026-12-16）: 画面「機能の開放」（`/feature-enablement`、`com.ses.featureenablement`）と緊急の総スイッチ `FEATURE_ENABLEMENT_ALLOWED` を
  撤去した。追加の機能は **全ての profile で設定ファイルの機能スイッチだけ** で開閉し、`application.yml` の既定は **全て ON**。V223 が menu と
  権限の行を消し、`t_feature_enablement_*` の表は残す（過去の記録。app は読み書きしない）。NF-02・NF-05・NF-06・NF-07 本人請求（DSAR）の
  機能は先に撤去済みで、本書の 2 章・4 章に残るそれらの記述と、画面での開閉・設定の記述は過去の記録として読む（現在の正本は本 1 章・3 章）。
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

- 画面・API・静的入口は Servlet filter（`FeatureSwitchFilter`、Spring Security より前。NF-05 の `/external-api/**` は `@Order(0)` の `ExternalApiSecurityConfig`）で **404** にする。
  - `/api/**` は `CustomErrorController` の 404 と同じ `ApiResult` JSON（`{"code":404,"message":"お探しのページは存在しないか、移動された可能性があります。","data":null}`）。
  - 画面・静的ファイルは `sendError(404)` で統一エラーページ（`error.html`）を表示する。
  - 認証・CSRF・`MenuPermissionFilter` より前に止めるので、管理者でも未認証でも同じ応答になる（管理者も迂回できない）。ただし画面 `/feature-enablement` と API `/api/feature-enablement/**` 自体はどの機能スイッチの対象でもなく、管理者（prod は 3.1 の主体だけ）が常に到達できる。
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
| `NF02` | `/service-desk/**`、`/customer-success/**`、`/api/service-desk/**`、`/api/customer-success/**`（親が閉なら子の入口も遮断） | `ServiceSlaScheduler#runSlaMonitoring`（5分毎）、`CustomerHealthScheduler#runDailySnapshot`（日次）、`ServiceRequestAttachmentCompensationScheduler#retryDue`（5分毎） | menu `service-desk`・`customer-success`、契約更新カレンダーの顧客ヘルス値（＋子の埋込み表示） |
| `NF02_CUSTOMER_PORTAL` | `/api/portal/customer/service-desk/**`（一覧・詳細・起票・返信・CSAT・添付 upload/download）。開の間も公開範囲（`visible-since`）外の問い合わせは同じ 404 | なし（scheduler は親 `NF02` に従う） | 顧客ポータル（`/portal/customer`）の「問い合わせ」タブ・起票/詳細/返信/CSAT モーダル・文言・script 参照（検収・契約・請求等の他タブは止めない） |
| `NF03` | `/certification-learning-skill-gap/**`、`/my/certification-learning-skill-gap/**`、`/api/certification-learning-gap/**`、`/api/my/certification-learning-gap/**` | `CertificationExpiryNotificationScheduler#dispatchToday`（日次） | menu `certification-learning-skill-gap`・`myCertificationLearningGap` |
| `NF03_CERTIFICATION_PII` | **URL は遮断しない**。資格申請・再申請で資格番号が空欄でない要求を `EngineerCertificationServiceImpl` が書込み・lock・暗号化の前に 400（`certification.record.numberEntryDisabled`）で拒否する | なし | 本人画面（`/my/certification-learning-skill-gap`）の申請モーダルの資格番号入力欄、再申請ダイアログの資格番号入力 |
| `NF04` | `/service-worker.js`、`/manifest.webmanifest` のみ | なし（4.4 参照） | manifest リンク、Service Worker 登録（`common.js` が既存登録と shell cache を解除） |
| `NF06` | `/import-center/**`、`/api/import-center/**`（upload・job 詳細・検証・preview・error export・source/mapping 管理） | なし（`ImportStageReconcileScheduler` は照合台帳回収のため閉でも止めない） | menu `import-center`（管理者のみ） |
| `NF07_RETENTION` | `/privacy/holds/**`、`/api/privacy/holds/**`、`/api/privacy/policies/**`、`/api/privacy/catalog`（filter と `PrivacyAccessGuard` が 404 にする。開でも `privacy-admin` 権限が要り、副入口 `HOLD_START`・`REL`・`REG` は各副入口の技術の条件が揃うまで閉じる） | なし（破壊的経路 D1〜D10 の hold gate と reconciler は閉でも動き、既存の hold を守る） | menu `privacy-retention` |
| `NF07_DSAR` | `/privacy/dsar/**`、`/api/privacy/dsar/**`（filter と `PrivacyAccessGuard` が 404） | `PrivacyDsarDeadlineScheduler`（通常の期限通知は止まり、代わりに未完了請求があれば日次で `FeatureEnablementConditionScheduler` の日の始まりの評価が `privacy-admin` へ閉鎖中の注意通知を送る。開示 package の削除 `PrivacyExportPackagePurgeScheduler` は閉でも止めない） | menu `privacy-dsar` |
| `NF10` | `/management-reports/**`、`/api/management-reports/**` | `ManagementReportScheduler#dispatchDue`（毎分。claim・生成・配布を開始しない） | menu `management-report` |

手動実行・テスト用の service メソッド（`processSlaCheck`、`monitorSlaClocks`、`processDailySnapshot`、`dispatch(asOf)` 等）はスイッチの対象外（本番画面・API の入口は上表の filter で止まる）。

## 3. 開閉の手順

1. 止める機能（と、その子）の環境変数を `false` にした task definition の revision を作る（`validate-task-definition.ps1` で確かめる）。
2. app を起動し直す。止めた機能のメニュー・画面・API・定期の処理は 404 または停止になる。登録した data は消えない。
3. 戻す時は、その環境変数を消す（既定の `true` に戻る）か `true` にして、起動し直す。

- NF-07 の保持・保全を ON のまま本番で使う前に、Journal の datasource と `privacy-admin` 2 名以上を用意する（4.7）。用意が無い間も起動は
  止めない（`PrivacyProductionConfigurationValidator` は WARN を出すだけ）が、保全の操作の一部は拒否される。
- DB の復元（PITR）では開閉は変わらない（開閉を DB に持たないため）。

## 4. 注意事項と機能ごとの条件

以前の本章にあった署名の種別（`[決]`・`[証]`。59 種）・署名の組・有効期限・延長・署名者の役割は、2026-11-29 の利用者決定 D-11・D-12 で**廃止した**（表・画面・API・job も V211・ENT-FE-C4 で撤去した）。各節の「条件」は system が自動で検査するもの、「企業が開く前に確かめること」は system が検査しないもの（一覧の正本は `deploy-runbook.md` §1.7 B）である。

### 4.1 共通

- **自動閉鎖の通則（D-4。全 13 件の開放単位に共通）**: 条件の不成立、評価できない状態の継続、親の閉鎖、総スイッチで開放単位が `AUTO_CLOSED` になった後は、**原因が解消しても自動では開かない**。開き直すには、原因を解消したうえで 3.2 の手順をやり直す（NF-05 はさらに再起動）。自動で元へ戻るのは、DB の開放状態が `OPEN` のまま実効値だけが閉じている一時の閉鎖（snapshot が古い `snapshot.stale`、評価できない状態 `unverifiable_since` が自動閉鎖に至る前）と、NF-07 の副入口 3 件（4.7.2。利用者が確認した例外）だけである。ただし、自動閉鎖（総スイッチの閉鎖を含む）を DB に書けていない間（下の `FEATURE_AUTO_CLOSE_PENDING`）は DB の行が `OPEN` のままで、再起動や総スイッチの戻しで、誰の操作も無しに開き得る（3.4 の「`true` に戻す前の確認」）。開放の時だけの条件（NF-02 の全社共通カレンダー。4.3）は、開いた後に外れても閉じない（警告だけ）ため、この通則の対象ではない。
  - 履歴・log に残る自動閉鎖の理由 code（画面と通知は業務の言葉の区分で出す）: `EVALUATION_UNVERIFIABLE`（評価できない状態が定期の評価の間隔の 3 倍＝既定 15 分続いた。DB・Journal に届かない等。それまでは一時の閉鎖）、`PARENT_CLOSED`（親が閉じた）、`MASTER_SWITCH_CLOSED`（総スイッチ。3.4）、NF-05 の `LEGAL_ENTITY_UNRESOLVED`・`NF05_RESTART_NOT_APPLIED`・`nf05.<方向>.configFingerprint.mismatch`（開いた時の接続の内容と今の設定が違う）・`.missing`（指紋が無い）、および不成立になった条件の code（評価器が返す最初の違反 code。code が無い時は `CONDITION_UNSATISFIED`）。`SCHEMA_V204` は V204 の作り直しの時の閉鎖。以前の `SIGN_OFF_*` と `nf05.<方向>.approvalDigest.*` は、古い DB の履歴にだけ残り、機能の行では「必要な条件が足りなくなったため」の区分で出る（申請・署名・署名の組を対象にした行は、対象が「以前の記録」になる）。
  - 定期の評価に依る自動閉鎖は scheduler が動いている間だけ働く（下の「全 scheduler 一括停止」）。そのため **scheduler を有効にしてから開放する**（`deploy-runbook.md` §4・§5.5.1）。
- **再起動の要否**: NF-05 以外の 11 件と画面の設定（公開範囲・名単・本人請求の 3 つの値）は再起動なしで切り替わる。`NF05_INBOUND`・`NF05_OUTBOUND` だけは「開く変更」に全停止での再起動が要る（閉じる変更は即時）。rolling 更新で新旧の状態・設定を混在させないこと（単一 instance 運用、SRE-5）。
- **全 scheduler 一括停止（`APP_SCHEDULING_ENABLED=false` / `app.scheduling.enabled=false`）の重要な制限**:
  - 業務の `@Scheduled` だけでなく、機能の開放の **`FeatureEnablementConditionScheduler`（定期の条件評価と自動閉鎖の書込みの再試行、日の始まりの評価・NF-02 のカレンダーの期限の接近の通知・DSAR 閉鎖中の未完了請求通知）も止まる**。
  - その間も、画面で開く・閉じる・設定を変える操作と手動の「再評価」は動くが、DB の状態や外部接続の変化（例: `privacy-admin` 人数の変化、Journal の不達、法人の未解決）による自動閉鎖と日次通知は走らない。drain 以外の常態では `APP_SCHEDULING_ENABLED=true` で運用する。
- **自動閉鎖の DB 書込み失敗時（`FEATURE_AUTO_CLOSE_PENDING`）**: 定期評価で条件不成立を検出したのに DB への `AUTO_CLOSED` の書込みに失敗した場合、その node はメモリ上の overlay（`overlay.<reason>`）で即時に実効閉にし、WARN `errorCode=FEATURE_AUTO_CLOSE_PENDING` を出して次周期に書込みを再試行する。**この WARN が出ている間（対応する `FEATURE_AUTO_CLOSED` が出る前）は再起動しない**（再起動するとメモリ overlay が消え、次の評価まで一瞬開き得る。やむを得ず再起動した場合は `deploy-runbook.md` §5.5.1 に従い直ちに画面で状態を確認・手動閉鎖する）。
- 機能スイッチは権限ではない。開放後のアクセス制御は従来どおり `SecurityConfig`・`MenuPermissionFilter`・action 権限で行う。
- 404 遮断は Spring Security より前で行うため、監査ログ（`ApiAuditFilter`）には記録されない（調査時は `logging.level.com.ses.config.feature=DEBUG`）。一方、開閉と設定の変更の操作そのものは全て `t_feature_enablement_event`・必須監査 `t_audit_log`（`method='FEAT_EN'`）・構造化ログ `FEATURE_ENABLEMENT_EVENT` に残る（NF-07 の理由と設定の値は、履歴の行にだけ残し、監査・通知・log には書かない。監査は全ての管理者が読めるため）。
- 閉の間も、prod 起動時の必須 secret 検査（`PWA_CONTEXT_SECRET`、資格番号の暗号鍵 `CERTIFICATION_NUMBER_CRYPTO_*` 等。`deploy-runbook.md` §1.0 の 1〜26）は変わらない。閉を理由に secret 供給を省略できない。
- 閉→開の補完は保証しない。閉の期間中に到来した期限・閾値を開放後にさかのぼって処理するかは各機能の既存ロジックに従う。

### 4.2 NF-01（`NF01`）

- **条件**: 固有の条件は無い（総スイッチだけ）。**企業が開く前に確かめること**: staging での動作（lifecycle runbook §6.4・§6.6）、公開前の read-only preflight（`scripts/nf01-readonly-preflight.ps1`）と 4.9.1 の確認 SQL の (1)・(2)（0件）、権限の設定を変える配備の運用（`deploy-runbook.md` §1.8）。
- 承認画面（`/approval`・`/api/approval/**`）は NF-01 の入口ではないため、開の期間中に起票されたライフサイクル例外承認の未決分は、閉の間も承認画面から決裁でき、決裁時にライフサイクル task へ反映される（`ApprovalSlaScheduler` も動く）。閉じる前に未決の承認依頼を確認するか、決裁を保留する運用にすること。
- 資産返却（NF-09）は NF-09 側の常時有効機能であり、`NF01` では止めない。ライフサイクル SLA 監視は開放後の実行日を基準に判定する。

### 4.3 NF-02（`NF02`）

- **条件**: 開放の時だけの条件 `calendar.companyWide`（`WorkCalendarConditionEvaluator` が、開く日（JST の本日）を有効期間に含む有効な全社共通カレンダーの登録を確認する。D-9 により、開いた後に年度替わり等でカレンダーが欠けても自動閉鎖はせず `missing_calendar` WARN を出す。J-16 により、暦の有効期間の終わりの 30 日前（`/system-config` の `feature-enablement.expiry-warning-days`）から（切れた後も）毎日 1 回、監査・管理者への通知・WARN で警告する（scheduler が有効な間）。照会失敗 `calendar.companyWide.unverifiable` も開放中は閉じず、開く操作だけ 409 にする）。法人既定を登録した法人はその有効期間に全社共通を参照しないため、法人既定に祝日・会社休日が含まれていることも確認する。**企業が開く前に確かめること**: B3 休日の H-1・H-2 の扱い、「第一段階」の実ブラウザの確認。
- 開の期間中に作成された問い合わせ添付は文書台帳に登録済みのため、閉の間も既存の文書 API（顧客 DataScope を持つ利用者）から参照できる。添付補償の再試行（`RETRY` 台帳）は閉の間は止まり、再開後の次回実行で再開する。
- SLA 違反監視は再開後の初回実行でその時点の時刻を基準に判定する。顧客ヘルスの月次 snapshot は閉の期間中に生成されない。契約更新カレンダーは閉の間、顧客ヘルス欄を「-」表示にする。
- 所有者修復 API（`/api/admin/nf02-nf03/ownership-repair`、管理者専用）と既存の請求問い合わせメモ（`t_invoice.portal_inquiry`）は常時有効。

#### 4.3.1 顧客ポータルの子単位（`NF02_CUSTOMER_PORTAL`）と公開範囲設定

- **条件**: 親 `NF02` が開いていること、公開範囲 `nf02-customer-portal.visible-since` の値が日時として正しいこと（未設定でもよい）。**企業が開く前に確かめること**: `g2r-browser-manual-acceptance.md`「第二段階」と起票・CSAT・詳細・返信モーダルの実ブラウザ確認。公開範囲に時刻を入れる場合は、その時刻以降の社内登録分の件名・本文・公開返信・公開添付の棚卸し。
- 閉の間は、顧客からの起票・返信・CSAT 回答・添付 upload/download が全て 404 になり、社内担当が内部サービスデスク（`/service-desk`）へ代理起票する運用になる。CSAT は missing input となり減点されない。
- **初回応答時刻の記録条件**: 社内担当が状態を `IN_PROGRESS`（「対応着手」「対応再開」）へ変更したとき、または `PORTAL_VISIBLE` の返信を登録したときの早い方で記録される（`INTERNAL` メモだけでは記録されない）。子が閉の間は受付後に「対応着手」を押せば計測でき、回答内容の記録は再び開いた時の公開対象を増やさないよう **`INTERNAL`（社内限定メモ）を推奨**する。
- **開いたときに顧客へ出る範囲（`PortalServiceRequestVisibilityPolicy`）**: 次のいずれかを満たす問い合わせだけを扱う（範囲外は 404）。
  1. portal から起票された問い合わせ（`channel='PORTAL'` かつ `portal_user_id` あり）
  2. 設定 `nf02-customer-portal.visible-since`（dev・test は `FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE`）以降に作成された問い合わせ（未設定なら該当なし）
  - 既定（未設定）では、**社内で登録した問い合わせとその返信・添付は顧客へ一切出ない**。公開開始時刻を設定する場合は、棚卸しを済ませてから、管理者が画面 `/feature-enablement` の「設定」で変える（次の判定から効く。年は 2000〜2100。画面は日本時間で入力する）。
  - なお、顧客ポータル全画面の Bootstrap 参照修正（RB-I18N）は `NF02_CUSTOMER_PORTAL` の開閉と無関係に初回配備から効くため、portal 共通画面の実ブラウザ確認は go-live 自体の前提である（`deploy-runbook.md` §1.7「初回配備から有効になる部分」）。

### 4.4 NF-04（`NF04`）

- **条件**: 固有の条件は無い。**企業が開く前に確かめること**: 利用者への案内、単一 instance / sticky session、端末内 30 日保存の扱い（P3-13）、B-NF04-4・P1-N4-1 案 A・P1-W309-1 (a) の残余、真機受入 S-01〜S-15。
- `NF04` の閉で止まるのは **PWA shell（`/service-worker.js`・`/manifest.webmanifest` と manifest リンク・SW 登録）だけ** である（閉の間は `common.js` が既存の SW 登録と `ses-pwa-shell-*` cache を解除し、オフライン中に画面を開き直せない）。
- **次は `NF04` が閉でも止めない（初回配備から常時有効。企業の決定と真機受入は go-live の前に行う）**:
  - 要員の日次入力の保存経路（`/api/my/pwa/{attendance,timesheet,expenses,change-requests}`、`/api/my/session-context`、`/js/pwa-queue.js`）。
  - ロック済み下書きの復元（`/offline.html` → `/api/my/pwa/restore/{reauthenticate,confirm}`。ローカルパスワードで login した session のみ有効で、本番の OIDC session では入口を隠して 403 で拒否する）。
  - server 側の idempotency ledger 清掃（`PwaClientMutationCleanupScheduler`）と session 破棄時の復元失効処理（`PwaRestoreSessionListener`）。

### 4.5 NF-10（`NF10`）

- **条件**: 固有の条件は無い（`APP_SCHEDULING_ENABLED=false` の間は `SchedulingConditionEvaluator` が助言（`ADVISORY`）を出す。開くのは妨げないが、有効にするまで定期配布は動かない）。
- **企業が開く前に決める・確かめること**: 確定版の配布の相手（§14.4）、「12回」の連続失敗（lease 期限超過の引き継ぎを含む）の数え方と所要時間の見込み（30分 lease との関係、§14.2）、`RETRY_EXHAUSTED_DISABLED` の業務側の連絡先と対応の手順、alert rule の閾値・評価窓・重要度・通知経路（§10.6）、NTP 同期と許容する本 node・DB 時刻差（`ses_report_schedule_clock_skew_seconds`、§11 P2-2）、tenant timezone を変える時の手順（§11 P2-3）、排水・検出 SQL・復旧の手順（§10.1〜§10.4）。
- 閉で止まるのは画面・API・`dispatchDue` である。閉じる時点で既に通知 outbox へ投入済みの配信通知は `NotificationOutboxScheduler` により送信され得るため、即時停止が要る場合は閉じる前に該当配信を取り消すこと。再開後の溜まった schedule は既存の `next_run_at` 計算に従う。

### 4.6 NF-03（`NF03`）と資格番号の子単位（`NF03_CERTIFICATION_PII`）

- **`NF03` 本体**: 固有の条件は無い。資格期限通知は実行日基準で閾値を判定するため、閉の期間中に到来した閾値の通知は開放後に送られない場合がある。
- **`NF03_CERTIFICATION_PII`**: 条件は親 `NF03` が開いていること。**企業が開く前に決めること**: 資格番号（`CERTIFICATION_PII`）と証憑（`CERTIFICATION_EVIDENCE`）の保持年数・破棄の方針（法令・規程。`first-release-scope-confirmation.md` §0・§2.1）。
- 子が閉の間も資格申請・取得日・有効期限・証憑 upload・HR 確認・学習計画・skill gap は使え、止まるのは本人の申請・再申請での資格番号の入力だけである（API に資格番号を付けて送ると 400 `certification.record.numberEntryDisabled`）。閉へ戻しても保存済みの暗号文は消えず、`certification.pii.view` 権限者は復号表示できる。資格番号の暗号鍵（`CERTIFICATION_NUMBER_CRYPTO_*`）は閉でも prod 起動時に必須である。

### 4.7 NF-07（`NF07_RETENTION`・`NF07_DSAR`・副入口 3 件）

計画: `.kiro/specs/privacy-retention-dsar/production-bridge-phased-plan.md`。prod では `NF07_RETENTION` と `NF07_DSAR` のどちらも DB の開放状態で開閉し、操作は有効な `privacy-admin` に限る（`PRIVACY_RETENTION_ENABLED`・`PRIVACY_DSAR_ENABLED`・`PRIVACY_APPROVAL_*`・`PRIVACY_DSAR_DUE_DAYS`・`PRIVACY_DSAR_PACKAGE_MAX_AGE`・`PRIVACY_DSAR_IDENTITY_RULE_REF` を prod に置くと起動しない）。

#### 4.7.1 閉のときの応答と常時動く保護

- 登録済みの入口（`/privacy/holds/**`・`/api/privacy/holds/**`・`/api/privacy/policies/**`・`/api/privacy/catalog`、DSAR は `/privacy/dsar/**`・`/api/privacy/dsar/**`）は `FeatureSwitchFilter` と `PrivacyAccessGuard` が同じ本文の 404 にする。遮断表に無い `/api/privacy/<x>` は非管理者が 403、一般管理者が 403、`privacy-admin` が Spring の 404 になる。
- 開閉に関係なく、prod の起動時には `ProductionSecurityConfigurationValidator` が「`'*'` を持つ group（`privacy-admin` 以外）に `privacy.*` の拒否行がある」ことを常に検査し、破壊的経路（D1〜D10）の `PrivacyHoldPathGuard` は掛けた hold を守り続ける。
- **DSAR が閉じている間の法定・運用期限の扱い**: `NF07_DSAR` を閉じても、受付済みの未完了請求（`t_privacy_request`）の `due_date` は止まらず進み続ける。通常の期限通知（`PrivacyDsarDeadlineScheduler`）は閉の間止まるため、代わりに日の始まりの評価（`FeatureEnablementConditionScheduler`）が未完了請求の件数と最も近い `due_date` を `privacy-admin` 全員へ毎日通知する（リンク先は `/feature-enablement`。「開き直すか、期限の管理を手で行ってください」と案内する）。

#### 4.7.2 開く条件・画面の設定・副入口（prod でも起動は止めない）

- **画面の設定（企業が決めて入れる。個人情報の管理者だけ。`PrivacyDsarRules`）**: `NF07_DSAR` は次の 3 つが揃わないと開けず、開いている間は未設定に戻せない。
  - 回答の日数 `nf07.dsar.due-days`（1〜366 日。新しく受け付ける請求から効く）
  - 開示する資料を保存する期間 `nf07.dsar.package-max-age`（1 時間〜366 日。単位の無い数値は日数、`12h` は時間数。新しく作る資料から効く）
  - 本人確認の手順書の名称と版 `nf07.dsar.identity-rule-ref`（4〜64 文字の 1 行。NFC にそろえて保存し、仮の名前・見えない文字・異体字の選択・私用領域を拒む。本人確認を済ませた請求は、確かめた時と同じ名称と版の間だけ進められる）
  - 設定の変更はその都度 snapshot から読み、再起動は要らない。既に決まった期限日・保存の期限・本人確認の記録は変わらない。
- **`NF07_RETENTION` の鍵**: 配備設定の Journal 接続 4 項目（`PRIVACY_JOURNAL_DATASOURCE_URL`・`_USERNAME`・`_PASSWORD`・`PRIVACY_JOURNAL_JOURNALID`）。
- **`NF07_RETENTION` の副入口（開放単位とは独立に要求ごとに判定。不足しても `NF07_RETENTION` 自体は閉じず、その副入口だけが閉じる。どの副入口も `NF07_RETENTION` が開いていることが前提）**:
  - `HOLD_START`（hold 開始）: Journal の開放の条件の結果が appender の権限で適合し、配備の設定 `privacy.hold.allowed-target-types`・`privacy.clock.max-skew` が有効。設定の不足は 409 `error.privacy.decisionUnknown`、Journal に書けない時は 503 `error.privacy.journalUnavailable`。
  - `REL`（hold 解除 `POST /api/privacy/holds/{holdId}/release`）: prod の verifier と、有効な trust 文書（発行者と承認者の anchor が、異なる authority・主体・鍵で `ACTIVE`。4.7.5）。不足時は 404。
  - `REG`（policy 登録・有効化 `POST /api/privacy/policies` 等）: prod の verifier と、有効な trust 文書（4.7.5）。不足時は 404。
  - **副入口の回復の規則（D-4 の例外。3 件とも利用者が確認した: `REL`・`REG` は 2026-11-23、`HOLD_START` は 2026-11-28。要件 §2 の D-10）**: 副入口は DB の開放状態を持たず、開く・閉じる操作の単位でもない。**技術の条件が戻れば、管理者の操作なしに自動で使えるようになる**。`NF07_RETENTION` 自体が閉じた時は、開放単位の通則（4.1）のとおり画面で開き直す。trust 文書・設定の**構造的な不足**（起動時の検査の timeout を含む）は自動では戻らず、直した後に再起動が要る（4.7.5）。副入口の閉鎖と再開は履歴（`SUBGATE_CLOSED`・`SUBGATE_OPENED`）に残り、管理者へ通知される。
- **評価器 `PrivacyProductionConfigurationValidator` が検査する条件**（不成立なら開けない・開いていれば自動閉鎖。起動時は WARN `NF07_PRIVACY_STOPPED_AT_STARTUP` を出すだけで **prod でも起動を止めない**。DSAR の不足は保持・保全を閉じない）:

| # | 条件 | 欠けたときの違反コード（例） |
|---|---|---|
| 2 | `privacy-admin` group が有効・未削除で `privacy.*` を許可し、`'*'`・`privacy.` 接頭辞の拒否行を持たない | `privacyAdminGroup.notGrantingPrivacy` |
| 3 | `privacy-admin` の有効な管理者（OIDC の方式は OIDC でログインできる管理者、LOCAL の方式はパスワードを持ち初回の設定を終えた管理者で `admin` を除く。ENT-AUTH-F1。break-glass 口座と `'*'`/`privacy.` 拒否 group 所属者を除く。一時的なアカウントロック中も数える）が **2 名以上**（日常の管理者 2 名）。`AdministratorContinuityGuard` は `NF07_RETENTION`・`NF07_DSAR` のどちらかが開いている間だけ 2 名未満への変更を拒否する（変更の対象に管理者がいる時だけ判定する。状態表を読めなければ 409 で拒否） | `privacyAdmins.insufficient[current=1;required=2]` / `privacyAdmins.oidcProviderUnavailable` |
| 4 | `privacy-admin` 以外の有効な group が `privacy.` 接頭辞の許可行を持たない | `privacyAllow.outsidePrivacyAdmin[<group key>;…]` |
| 5 | DSAR: 画面の設定の回答の日数（1〜366）・保存期間（1時間〜366日）・本人確認の手順書の名称が有効で、F2 provider が 1 件以上登録済み | `dsar.dueDaysUnset` / `dsar.packageMaxAgeUnset` / `dsar.identityRuleUnset` / `dsar.providersUnregistered` |
| 6 | 保持・保全: Journal の開放条件（`PrivacyJournalStartupVerifier.enablementResult`、appender 権限）が適合（最低 `app.feature-enablement.journal-reverify-interval`＝既定 10 分間隔で再検査） | `journal.notConfigured` / `journal.privilege.missing:pj_head.INSERT` / `journal.unreachable`（評価できない類） |

- **監視**: 条件が外れた時は、定期の評価が `AUTO_CLOSED` にし、管理者へ通知する。副入口は WARN `errorCode=FEATURE_SUBGATE_<CLOSED|OPENED>`。DSAR の期限の警告日数は `PRIVACY_DSAR_DEADLINE_WARNING_DAYS`（prod でも設定できる運用値）。

#### 4.7.3 決定 ID 束縛の digest（廃止）

以前の組 `NF07_DECISION_BINDING`（D-01・D-06・D-09）の digest の正規形・golden vector と、`privacy.approval.*` の設定は、ENT-FE-C3 で廃止した（`PrivacyDecisionBinding` は無い）。dev・test（`source=properties`）で読む設定は、`privacy.retention.enabled`・`privacy.dsar.enabled`・`privacy.dsar.due-days`・`privacy.dsar.package-max-age`・`privacy.dsar.identity-rule-ref` である（prod では全て設定禁止）。既にある hold の Journal の event の検証（request_hash の V1 と V2 の混在）と、本人請求の記録の形は変えていない。

#### 4.7.4 開く手順と `privacy-admin` 確認 SQL

1. **privacy-admin の割当**（2 名以上が条件、推奨 3 名。対象者は企業の責任者が決め、割当後に監査 `PRIVACY_ADMIN_GROUP_CHANGED` と通知で確かめる。`PUT /api/permission-groups/users/{id}` で `privacy-admin` **だけ**を割り当てる）:
   ```sql
   SELECT COUNT(DISTINCT u.id) FROM t_user_permission_group upg
     JOIN m_permission_group pg ON pg.id = upg.group_id
     JOIN sys_user u ON u.id = upg.user_id
    WHERE upg.tenant_id = :tenant AND upg.deleted_flag = 0
      AND pg.tenant_id = :tenant AND pg.group_key = 'privacy-admin' AND pg.enabled = 1 AND pg.deleted_flag = 0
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
2. **Journal の接続**: `PRIVACY_JOURNAL_*` を `nf07_journal_appender` で設定して起動し、`[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）` を確認する（`deploy-runbook.md` §3.6）。
3. **画面の設定を入れる（`NF07_DSAR` を開く場合）**: `privacy-admin` が「設定」で 3 つの値を入れる（理由は必須。値と理由は個人情報の管理者だけに見える）。
4. **開く**: `privacy-admin` 1 名が `NF07_RETENTION` / `NF07_DSAR` の確認画面で、条件・設定の値・今の状態（個人情報の管理者の人数、有効な保存期間の規則の件数、開始者の分からない hold の解除を認める設定か、副入口の状態）を確かめ、理由を書いて開く（即時開、再起動不要）。

#### 4.7.5 policy の登録・有効化（副入口 `REG`）と trust 文書（`REL`・`REG` 共用）

- **副入口 `REG`（`POST /api/privacy/policies`・`/{id}/activate`・`/{id}/withdraw`）**: `NF07_RETENTION` が開いており、trust 文書に授権 tenant を含む有効期間内の Ed25519 `ACTIVE` anchor が 1 件以上ある間だけ開く（不足時は 404。副入口は開く・閉じる操作の単位ではないため、条件が揃った時点から使える。4.7.2 の回復の規則）。登録する人と有効にする人は別の `privacy-admin`（業務の中の二人の確認。system が同じ人を拒む）。
- **trust 文書（`PRIVACY_TRUST_KMS_ANCHOR_FILE`・`PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE`・任意 `PRIVACY_TRUST_KMS_RELOAD_INTERVAL`）**: EFS の読取り専用 mount（例: `/app/privacy-trust`、`deploy-runbook.md` §1.6 の 11・§4.6。mount 先に `/`・`/app`（完全一致）と、`/app/config`・`/app/uploads` とその下は使えない。`validate-task-definition.ps1` は app の container の全ての mount について、`/`・`/app` への mount（完全一致。`/app` の下の他の path には mount してよく、uploads は `/app/uploads` に mount する）、`/app/config` とその下への mount、`//`・`/./`・`/../` を含む `containerPath`、`workingDirectory` の設定も FAIL にする）に置く。設定・文書の構造的不備は起動時に ERROR `NF07_TRUST_STRUCTURE_INVALID` を出して副入口 `REL`・`REG` だけを閉じ、**prod の起動自体は止めない**（FE-C04。成否の変化は履歴 `SUBGATE_CLOSED`・`SUBGATE_OPENED` と通知に出る）。**構造的な不足（起動時の検査が 20 秒で終わらない `trust.kms.document.timeout` を含む）は起動時にだけ検査するため、設定・文書を直した後に再起動するまで副入口は閉じたまま**である（`PrivacyTrustStartupValidator`）。再起動なしで戻るのは時間要因（鮮度の上限・有効な anchor の有無）と実行中の読取りの失敗だけ。順序は「trust 文書を EFS に置く → `PRIVACY_TRUST_KMS_ANCHOR_FILE`・`PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE` を設定して再起動する」（`deploy-runbook.md` §4.6）。

### 4.8 NF-06（`NF06`: 取込センター画面と開放の前提）

正本: `.kiro/specs/data-migration-import-center/a1a-ingress-operations.md`。開いても apply 系は含まない（B-NF06-3）。

- **鍵と画面の設定**:
  - 鍵: `IMPORT_ROW_REFERENCE_HMAC_KEY`（secret store から注入。Base64 で復号後 32 byte 以上。開発用・test 用の鍵は不可。差し替えると過去のエラー CSV の行参照と照合できなくなる）。
  - 取り込みを許す元のシステムの名単 `nf06.import-admission.source-codes`（画面の「設定」。1〜50 件。英字で始まる小文字の英数字と `_`・`-`、64 文字まで。昇順にそろえて保存する）。先にここで code を決めて登録し、`NF06` を開いた後に取込センターで同じ code の元のシステムを登録する。変えると、受付の途中の取り込みは 403 で拒否され、取り込み直す。`NF06` が開いている間は空にできない。prod では `IMPORT_ADMISSION_*` を置くと起動しない。
  - **企業が開く前に確かめること**: raw CSV の保持期間と preview のマスクの扱い（法令・規程）、LB idle timeout 130 秒以上（SRE-4・SRE-5）、全 instance が同じアプリ DB user 名を使い alternating-users rotation をしないこと、LB timeout 後の回復と行参照鍵が無い時の 503 の表示。
- **評価器 `ImportCenterEnablementConditions` が検査する条件**（不成立でも **prod の起動は止めず**、開けない・開いていれば自動閉鎖する）:
  1. 取込元の名単が 1 件以上あり、形が正しい（`ImportAdmissionPolicy`）。設定の tenant の形が正しい。
  2. `IMPORT_ROW_REFERENCE_HMAC_KEY` が有効で本番用。
  3. `import.metadata.manage` を管理者専用の group が明示の許可行で許可し（`role-admin` は必須。`privacy-admin` は有効な group があれば要る。V193 の seed）、それ以外の有効な group に実効の許可が無い（group の許可・拒否を評価した結果で判定し、拒否行の有無では判定しない。操作者ごとの判定は開放の条件ではなく、要求ごとの action 権限が行う）。
  4. **単一法人前提**: `SELECT COUNT(DISTINCT legal_entity_id) FROM m_organization_unit WHERE legal_entity_id IS NOT NULL AND deleted_flag = 0;` が `1`（新規導入は V60 の `LEGACY` のみで `0` のため、開く前に法人を持つ組織を登録する）。
  5. 透過再接続・複数 host の JDBC URL 禁止（`ImportJdbcReconnectGuard` は常時起動時に検査）。
- **名単の束縛**: 受付の token は名単の指紋（SHA-256 の先頭 16 桁）へ束縛され、2 段の間に名単が変われば 403 になる。監査の uri には名単そのものではなく `sources=<指紋の先頭16桁>` を残す。以前の `NF06_ADMISSION`（決定 ID・digest・golden vector）は廃止した。

- **エラー CSV の最終行 `#END`**: 最終行 `#END,<code行の件数>,<REJECTED行の件数>` はデータ行ではないため、Excel や script で集計する前に件数一致を確かめてから除外する（最終行が無い・件数が合わない CSV は途中切断のため再出力する）。

### 4.9 NF-01 の子単位: 二者確認（`NF01_DUAL_CONFIRMATION`）

- **条件**: 親 `NF01` が開いていること、証跡種別が許可値の外の行が 0 件であること（下の SQL (1)・(2)。開いた後も検査し続け、揺れた行が入れば閉じる）。**企業が開く前に決める・確かめること**: comment 2 列の保存期間・見せる範囲・営業代理提出時の差戻し理由の伝え方、break-glass の incident の間の扱い、`deploy-runbook.md` §1.7.1 の手動確認 9 項目。prod では旧い `FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF` を置くと起動しない。
- **評価器 `LifecycleDualConfirmationEnablementConditions`**（不成立でも **prod の起動は止めない**）: 下の確認 SQL (1)・(2)（許可値外の証跡種別が 0 件）を検査する。
- **閉じる時の注意**: 閉に戻しても、開の間に作った有効な `DUAL_CONFIRMATION` テンプレートは残る（画面の閉鎖確認ダイアログが件数を警告する）。閉の間は該当テンプレートを無効化するか、`DUAL_CONFIRMATION` を含まない版へ改定すること（下の SQL (3) で確認）。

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
