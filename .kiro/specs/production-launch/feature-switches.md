# 機能の開放・機能スイッチ運用手順（全13開放単位: NF-01 / NF-02 / NF-03 / NF-04 / NF-05 / NF-06 / NF-07 / NF-10、子スイッチ3件を含む）

- 状態: 本書は手順と条件の説明で、完了の記録ではない。**本書に出る基盤の準備・実機と staging の確認・企業が決める値は全て未取得で、本番は NO-GO のまま**（一覧と状態の正本は `deploy-runbook.md` §1.7 の A・B）。
- 対象: S-NF 機能として公開可否を制御する全 13 件の開放単位（`NF01`・`NF01_DUAL_CONFIRMATION`・`NF02`・`NF02_CUSTOMER_PORTAL`・`NF03`・`NF03_CERTIFICATION_PII`・`NF04`・`NF05_INBOUND`・`NF05_OUTBOUND`・`NF06`・`NF07_RETENTION`・`NF07_DSAR`・`NF10`）。
- 位置づけ: **権限ではなく公開可否のゲート**。閉（OFF）の機能は管理者を含む全ロール・未認証利用者から 404 で遮断される。
- 実装: `com.ses.featureenablement`（`FeatureEnablementCatalog`・`DatabaseFeatureEnablementStateSource`・`FeatureEnablementService`・`FeatureEnablementSettingChangeService`・V203／V204／V211 の 4 表（世代・開放状態・設定・履歴）・画面 `/feature-enablement`・API `/api/feature-enablement/**`）および `com.ses.config.feature`（`Feature`・`FeatureSwitchProperties`・`FeatureSwitches`・`FeatureSwitchFilter`）。設計の正本は `.kiro/specs/feature-enablement-console/design.md`。
- **環境の源（`app.feature-enablement.source`）による違い**:
  - **prod（`source: database` 固定。他の値では起動しない）**: 全 13 件の開放単位は DB の開放状態（初期は行なし＝`CLOSED`）で出荷し、**管理者 1 名が画面「機能の開放」（`/feature-enablement`）で条件・設定の値・影響を確かめ、理由を書いて**機能ごとに開く（閉じる操作も 1 名で即時。署名の登録と二人目の承認は 2026-11-29 の利用者決定 D-11・D-12 で廃止した）。旧い開閉の環境変数（`FEATURE_NF01_ENABLED`・`PRIVACY_RETENTION_ENABLED`・`INTEGRATION_HUB_PUBLIC_API_ENABLED` 等）や、画面の設定へ移したか廃止した値（`FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF`・`FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE`・`IMPORT_ADMISSION_*`・`PRIVACY_APPROVAL_*`・`PRIVACY_DSAR_DUE_DAYS`・`PRIVACY_DSAR_PACKAGE_MAX_AGE`・`PRIVACY_DSAR_IDENTITY_RULE_REF`・`INTEGRATION_HUB_*_DECISION_ID`・`*_APPROVAL_DIGEST`）を配備の設定（`environment`・`secrets`・`SPRING_APPLICATION_JSON`・system property）に置くと、値に依らず `FeatureEnablementProductionValidator` が起動を中止し、task definition 照合 `validate-task-definition.ps1` も両 phase で FAIL にする（FE-E01・FE-E02）。配備の環境変数に残るスイッチは緊急の総スイッチ `FEATURE_ENABLEMENT_ALLOWED`（既定 `true`）だけである。
  - **dev・test（既定 `source: properties`）**: 開発と単体・統合試験のため、従来どおり `application.yml`（全て `false`）・`application-test.yml`（NF-05 を除き `true`）の property / 環境変数から読む。ローカルや試験で画面 `/feature-enablement` の DB 管理を動かす場合は `app.feature-enablement.source=database`（`APP_FEATURE_ENABLEMENT_SOURCE=database`。prod では設定禁止）を指定する。
- 対象外: **NF-08**（目録に含めない。外部送信は code の定数と prod の起動時検査で閉じたままで、`AI_EXTERNAL_SEND_ENABLED=true` を置いた prod の起動は B2c-2 の完了と独立 Review まで `AiProductionApprovalGate` が拒否し続ける。置かなければ app は起動し、外部送信だけが閉じている）、**NF-09**（常時有効）。
- **NF-07** は保持・保全（`NF07_RETENTION`。副入口 `HOLD_START`・`REL`・`REG` を持つ）と本人請求（`NF07_DSAR`）を親子にしない 2 つの最上位の開放単位として扱う。副入口 3 件は開放単位と違い、技術の条件が戻れば自動で使えるようになる（利用者が確認した例外。4.7.2）。
- **NF-06** は開放単位の公開可否に加えて、取込元の名単（画面の設定）を要求のたびに確かめる本番 admission port（Q-5、`.kiro/specs/data-migration-import-center/a1a-ingress-operations.md` §10）でも制御する。apply 系は開閉と無関係に閉じている（同 §1）。

## 1. 開放単位・スイッチ一覧

| 開放単位（`Feature`） | 親 | prod の開閉と再起動（`source=database`） | dev・test の設定キー / 環境変数（`source=properties`。**prod では設定禁止**） | 既定値（prod / dev / test） |
|---|---|---|---|---|
| `NF01` ライフサイクル管理・退社ゲート | — | `/feature-enablement`（管理者 1 名で即時開・即時閉） | `app.features.nf01.enabled` / `FEATURE_NF01_ENABLED` | `CLOSED` / `false` / `true` |
| `NF01_DUAL_CONFIRMATION` 二者確認の提出・確認・差戻し（4.9） | `NF01` | 同上（親 `NF01` が開の間だけ実効開） | `app.features.nf01-dual-confirmation.enabled` / `FEATURE_NF01_DUAL_CONFIRMATION_ENABLED` | `CLOSED` / `false` / `true` |
| `NF02` カスタマーサクセス・サービスデスク（内部画面。4.3） | — | 同上 | `app.features.nf02.enabled` / `FEATURE_NF02_ENABLED` | `CLOSED` / `false` / `true` |
| `NF02_CUSTOMER_PORTAL` 顧客ポータルの問い合わせ（4.3.1） | `NF02` | 同上（親 `NF02` が開の間だけ実効開。公開範囲は「設定」タブ） | `app.features.nf02-customer-portal.enabled` / `FEATURE_NF02_CUSTOMER_PORTAL_ENABLED` | `CLOSED` / `false` / `true` |
| `NF03` 資格・学習・スキルギャップ（4.6） | — | 同上 | `app.features.nf03.enabled` / `FEATURE_NF03_ENABLED` | `CLOSED` / `false` / `true` |
| `NF03_CERTIFICATION_PII` 資格番号（`CERTIFICATION_PII`）の入力（4.6） | `NF03` | 同上（親 `NF03` が開の間だけ実効開） | `app.features.nf03-certification-pii.enabled` / `FEATURE_NF03_CERTIFICATION_PII_ENABLED` | `CLOSED` / `false` / `true` |
| `NF04` 要員 PWA シェル（Service Worker・manifest。4.4） | — | 同上 | `app.features.nf04.enabled` / `FEATURE_NF04_ENABLED` | `CLOSED` / `false` / `true` |
| `NF05_INBOUND` 公開 API（read API・inbound webhook。4.10） | — | `/feature-enablement`（**開く変更は次の再起動で反映**、閉じる変更は即時） | `integration.hub.public-api.enabled` / `INTEGRATION_HUB_PUBLIC_API_ENABLED` | `CLOSED` / `false` / `false` |
| `NF05_OUTBOUND` 外部 webhook 送信（outbound transport。4.10） | — | 同上（**開く変更は次の再起動で反映**、閉じる変更は即時） | `integration.hub.external-transport.enabled` / `INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED` | `CLOSED` / `false` / `false` |
| `NF06` データ移行・取込センター（apply 系は含まない。4.8） | — | `/feature-enablement`（管理者 1 名で即時開・即時閉） | `app.features.nf06.enabled` / `FEATURE_NF06_ENABLED` | `CLOSED` / `false` / `true` |
| `NF07_RETENTION` 保持・保全（policy 説明・catalog・hold。副入口 3 件。4.7） | — | 同上（行為者は `privacy-admin` のみ） | `privacy.retention.enabled` / `PRIVACY_RETENTION_ENABLED` | `CLOSED` / `false` / `true` |
| `NF07_DSAR` 本人請求（DSAR。4.7） | — | 同上（行為者は `privacy-admin` のみ） | `privacy.dsar.enabled` / `PRIVACY_DSAR_ENABLED` | `CLOSED` / `false` / `true` |
| `NF10` 定期管理レポート（4.5） | — | 同上 | `app.features.nf10.enabled` / `FEATURE_NF10_ENABLED` | `CLOSED` / `false` / `true` |

- **子単位（子スイッチ）**: 親機能の一部だけを後から公開するための開放単位。**実効値は「親が開 かつ 子が開」**で、親が閉なら子の状態に関係なく閉になる。DB の源では親が閉鎖（手動閉鎖・自動閉鎖）すると、開いていた子も同じ transaction で `AUTO_CLOSED(PARENT_CLOSED)` になる（親を開き直しても子は自動では開かず、改めて画面で開く）。テンプレートで使う識別子は従来どおり kebab-case（`disabledFeatures.contains('nf02-customer-portal')` 等）。
- **顧客ポータルの問い合わせの公開範囲（`nf02-customer-portal.visible-since`）**:
  - **prod（`source=database`）**: 管理者 1 名が画面 `/feature-enablement` の「設定」で、変更前・変更後の値と広がる・狭まるの警告を確かめ、理由と確認の印を付けて変える。再起動なしで次の判定から効く（未設定＝portal 起票のみ）。環境変数 `FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE` は置くと起動しない。
  - 同じ「設定」で変える値はほかに、NF-06 の取込元の名単（4.8）と NF-07 の本人請求の 3 つの値（4.7）がある。
  - **dev・test（`source=properties`）**: `app.features.nf02-customer-portal.visible-since`（環境変数 `FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE`、offset 付き ISO-8601。test profile は既存テストのため `2000-01-01T00:00:00+09:00`）。不正な値（offset 無し等）は起動失敗になる。詳細は 4.3.1。
- **DB 状態の反映と鮮度（`source=database`）**:
  - 変更を行った node は transaction commit の直後（`afterCommit`）に snapshot を読み直すため、同じ node では開いた・閉じた・設定を変えた直後の要求から新しい状態になる。他 node（単一 instance 運用では予備）は世代（`t_feature_enablement_generation`）を `app.feature-enablement.refresh-interval`（既定 `5s`）ごとに確認して読み直す。
  - DB 障害等で最後の成功読取りから `app.feature-enablement.max-staleness`（既定 `60s`）を超えると、全 13 件の開放単位が **fail-closed**（理由 `snapshot.stale`）で実効閉になる。これは DB の開放状態（`OPEN`）を変えない一時の閉鎖で、DB が復旧して読み直せれば、開き直さずに元の実効値へ戻る（条件の不成立による自動閉鎖 `AUTO_CLOSED` とは別。自動閉鎖の後は 4.1 のとおり自動では開かない）。NF-05 も同じ間は実効閉（`IntegrationHubRuntimeSwitch` の一時の閉鎖。producer は outbox への書込みを続け、worker は claim を止める）で、復旧すれば同じ process の中で再開する。
- **dev・test（`source=properties`）の注意**:
  - ローカル起動（`mvn spring-boot:run`）で特定の NF 画面を簡単に試す場合は、対象の `FEATURE_NF0x_ENABLED=true` 等を設定して起動する（値を `ture` 等の解釈できない文字列にすると bind 失敗で起動しない）。
  - test profile（`src/test/resources/application-test.yml`）は既存テストの意味を保つため NF-05 以外を全て `true` にしており、OFF 時の遮断や DB 源の挙動は `com.ses.config.feature`・`com.ses.featureenablement` 配下のテストで検証する。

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
| `NF05_INBOUND` | `/external-api/**`（`ExternalApiSecurityConfig` および runtime switch が 404 JSON を返す。監査行は書かない。ただし起動時開→実行中閉の間で backup 静止中の要求だけは 503 `BACKUP_QUIESCED`。LB/WAF でも D-1 で遮断する） | 両方向が起動時から閉なら `IntegrationHubRetentionPurgeScheduler` を生成しない | —（内部管理画面は管理者専用のまま） |
| `NF05_OUTBOUND` | 外部 HTTP 送信を行わない（内部管理 API は止めない） | outbound dispatch・worker（実行中に閉じた場合は新規 dispatch を止め、処理中は `KILL_SWITCH`、確定閉鎖後の未送信行は DLQ `STARTUP_REVALIDATION_REQUIRED`） | — |
| `NF06` | `/import-center/**`、`/api/import-center/**`（upload・job 詳細・検証・preview・error export・source/mapping 管理） | なし（`ImportStageReconcileScheduler` は照合台帳回収のため閉でも止めない） | menu `import-center`（管理者のみ） |
| `NF07_RETENTION` | `/privacy/holds/**`、`/api/privacy/holds/**`、`/api/privacy/policies/**`、`/api/privacy/catalog`（filter と `PrivacyAccessGuard` が 404 にする。開でも `privacy-admin` 権限が要り、副入口 `HOLD_START`・`REL`・`REG` は各副入口の技術の条件が揃うまで閉じる） | なし（破壊的経路 D1〜D10 の hold gate と reconciler は閉でも動き、既存の hold を守る） | menu `privacy-retention` |
| `NF07_DSAR` | `/privacy/dsar/**`、`/api/privacy/dsar/**`（filter と `PrivacyAccessGuard` が 404） | `PrivacyDsarDeadlineScheduler`（通常の期限通知は止まり、代わりに未完了請求があれば日次で `FeatureEnablementConditionScheduler` の日の始まりの評価が `privacy-admin` へ閉鎖中の注意通知を送る。開示 package の削除 `PrivacyExportPackagePurgeScheduler` は閉でも止めない） | menu `privacy-dsar` |
| `NF10` | `/management-reports/**`、`/api/management-reports/**` | `ManagementReportScheduler#dispatchDue`（毎分。claim・生成・配布を開始しない） | menu `management-report` |

手動実行・テスト用の service メソッド（`processSlaCheck`、`monitorSlaClocks`、`processDailySnapshot`、`dispatch(asOf)` 等）はスイッチの対象外（本番画面・API の入口は上表の filter で止まる）。

## 3. 画面「機能の開放」（`/feature-enablement`）による開閉手順（prod 正本）

### 3.1 操作できる主体と初回配備（go-live）の位置づけ

- **操作できる主体（`FeatureEnablementActorPolicy`）**:
  - prod では、ログインの方式（`LOGIN_MODE`。`deploy-runbook.md` §1.0 の43）が `OIDC` なら **IdP が MFA を保証した OIDC の session でログインした有効な `管理者`**、`LOCAL` なら **認証アプリ（TOTP）で確かめた local の session でログインした有効な `管理者`**（回復コードで入った session と、回復コードから登録し直して24時間の間は不可。変更の前は15分以内の確認（step-up）が要る。ENT-AUTH-F1）に限る。break-glass の口座・break-glass incident（配備の設定による緊急の入口を含む）の session・初回 bootstrap（再開を含む）の session では使えない（403）。判定は `PrivilegedSessionPolicy`（認証の強さの唯一の判定 `AuthenticationAssuranceResolver`）。MFA の根拠は IdP の保証（login の時に、ID token と UserInfo を合わせた claim（同じ名前は ID token の値が優先）の `amr`／`acr` を設定の許可値と照合した結果。`amr` と `acr` は別々に判定し、読めない claim だけを無いものとして扱う。どちらも成り立たなければ「保証なし」。`OidcLoginUser.isMfaAssured`。許可値は `deploy-runbook.md` §1.0）で、SES の local の TOTP の登録・検証は要らない（local の TOTP を登録するのは break-glass の口座だけである）。判定の機構の正本は `feature-enablement-console/design.md` §11.2。
  - **`NF07_RETENTION`・`NF07_DSAR` を開く・閉じる操作と、NF07 の設定（`nf07.dsar.*`）を変える操作・値と理由の閲覧**は、上記に加えて有効な **`privacy-admin` group の所属者**に限る（開く条件として 2 名以上。日常の管理者 2 名）。個人情報の管理者でない管理者には、NF07 の設定は「設定済み／未設定」だけを見せ、履歴の値と理由も見せない。
  - **二人目の承認は無い**（要件 §2 の D-11）。代わりに、全ての操作が履歴（`t_feature_enablement_event`。追記専用）・必須監査・全ての管理者への通知に残り、条件を system が自動で検査する。**業務の中の二人の確認（hold の解除、保存期間の規則、開示、NF01 の二者確認、文書の廃棄）は変わらない**。
- **初回配備（go-live）との関係（`deploy-runbook.md` §1.7）**:
  - 初回配備と初回 bootstrap（同 §3〜§5）は全 13 件の開放単位が `CLOSED` のまま完了し、**go-live（利用者への公開）の必須前提は「基盤・中核機能・常時有効の部分」だけ**である。
  - 各 S-NF 機能は go-live の時点で開いている必要は無く、それぞれの基盤の準備と企業の確認（`deploy-runbook.md` §1.7 B）が揃った機能から、以下の手順で 1 機能ずつ system の中で開く（ただし `INTEGRATION_HUB_BOUND_TENANT_ID` は将来の `NF05_OUTBOUND` 開放に備え、初回の起動から全ての起動で同じ値を設定し続ける）。

### 3.2 1つの機能を開く手順（管理者 1 名）

1. **基盤・配備設定の準備（必要な機能のみ）**:
   - 常時必須の鍵（`PWA_CONTEXT_SECRET`・`CERTIFICATION_NUMBER_CRYPTO_*` 等）は初回配備から入っている。
   - 機能固有の配備設定・DB 状態が要る機能（NF-02 の全社共通カレンダー、NF-05 の鍵・pepper・truststore・許可一覧と outbound の `NF05_OUTBOUND_OFF` 記録、NF-06 の `IMPORT_ROW_REFERENCE_HMAC_KEY` と法人を持つ組織 1 件、NF-07 の `privacy-admin` 2 名以上・Journal 接続 `PRIVACY_JOURNAL_*`、副入口 REL/REG を使うなら `PRIVACY_TRUST_KMS_*`）を先に整える。task definition を変えた場合は全停止で再起動しておく。
2. **企業が決めた値を入れる（必要な機能のみ）**: 画面の「設定」で、NF-06 の取込元の名単、NF-07 の本人請求の 3 つの値、（入れるなら）NF-02 顧客ポータルの公開範囲を入れる。理由（必須）と確認の印が要り、変更前・変更後・行為者・理由が履歴に残る。
3. **開く**: 「機能」の一覧で対象の行の「開く」を押す。確認画面に、機能の説明と影響、条件の検査の結果（足りないものは、何を・どの画面で・誰が直すか）、関係する設定の値、NF-05 は接続の内容（「この内容で開く」の印が要る）、NF-07 は今の状態（個人情報の管理者の人数・有効な保存期間の規則の件数・副入口の状態）が出る。理由（必須。500 文字以内。個人名・連絡先を書かない）と確認の印を付けて実行する。
   - 確認画面を出してから実行までに、条件・設定の値・接続の内容・状態が変わっていれば 409 になり、最新の内容を見せ直す。足りない条件があれば開けない。
   - 足りない条件がある時・開けなかった時は「システムの管理担当に伝える番号」が出る。管理担当は、その番号で log の `FEATURE_ENABLEMENT_CONDITION` を引き、条件の code を知る。
4. **反映と確認**:
   - **NF-05 以外の 11 件**: 実行と同時に `OPEN`（実効値「開」）になり、再起動なしで画面・API・メニューが開き、scheduler も次回実行から動く。全ての管理者へ通知する。
   - **`NF05_INBOUND`・`NF05_OUTBOUND`**: 実行すると `OPEN_PENDING_RESTART`（実効値はまだ「閉（この起動では閉）」）になる。全停止で再起動すると、起動前の読取り（`IntegrationHubEnablementBootResolver`）がこの起動の開閉を決め、起動の後の反映（`IntegrationHubBootDecisionRecorder`。port を開く前）が `OPEN` を書く（outbound は `QUARANTINING` → 旧行 0 件で `ON`）。この `OPEN` を DB に書けなかった起動は閉じたままで、`AUTO_CLOSED(NF05_RESTART_NOT_APPLIED)` になるため、開く操作と再起動をやり直す（`deploy-runbook.md` §5.5.1）。`NF05_INBOUND` を開いた起動を確認した後、LB/WAF の `/external-api/**` 遮断（SRE-2）を、取り決めた送信元 CIDR だけを通す rule に切り替える。

### 3.3 問題発生時に 1 つの開放単位だけ閉じる手順（管理者 1 名・即時）

1. 管理者 1 名（NF-07 は `privacy-admin` 1 名）が `/feature-enablement` の「機能」の一覧で対象行の「閉じる」を押し、理由の区分（`MANUAL_SECURITY_INCIDENT`・`MANUAL_OWNER_DECISION`・`MANUAL_CONDITION_DOUBT`・`MANUAL_OPERATION_ERROR`・`MANUAL_VERIFICATION`・`MANUAL_OTHER`）を選び、必要なら自由記述の理由を書いて確定する（NF-01 二者確認で有効な DUAL テンプレートが残っている場合は確認ダイアログに件数の警告が出る。一覧に見せた状態と DB の状態が違えば、読み直してからやり直す）。
2. **再起動なしで即時に** `MANUALLY_CLOSED`（実効値「閉」）になり、対象 URL が 404 に戻る（親を閉じると開いていた子も同時に `AUTO_CLOSED(PARENT_CLOSED)` になる。`NF05_INBOUND` を閉じた場合はあわせて LB/WAF の `/external-api/**` 遮断を戻す）。
3. 閉の間も止まらないもの（2 章の表の「止める scheduler・worker」欄の但し書きと、4 章の各節の「閉でも止めない」の記述）を確認し、必要なら追加の運用対処を行う。再び開くときは原因を解消した後に 3.2 の手順で行う。

### 3.4 緊急の総スイッチ（`FEATURE_ENABLEMENT_ALLOWED=false`）と誤設定の代償

- 画面 `/feature-enablement` や DB の書込み経路自体に問題があって画面から閉じられない緊急時、および **PITR（backup からの復元）の後の最初の起動**（`ops/backup/runbooks/restore-cutover.md` §4.7）にだけ、task definition の `FEATURE_ENABLEMENT_ALLOWED=false`（`deploy-runbook.md` §1.0 の 42）で全停止・再起動する。
- 起動時に**開いていた（`OPEN` / `OPEN_PENDING_RESTART`）全ての開放単位が一括で `AUTO_CLOSED(MASTER_SWITCH_CLOSED)`** になり（元から閉じていた単位は閉のまま）、NF-05 outbound の barrier も `OFF` に書き直される。`false` の間は、開く操作と設定の変更が全て 409 で拒否される（閲覧と閉じる操作は可能）。
- **総スイッチを与える場所は環境変数だけ**: prod は、起動の時に環境変数 `FEATURE_ENABLEMENT_ALLOWED`（Environment の環境変数の源の値）、process の環境変数の同じ変数、`app.feature-enablement.allowed` の実効値（Spring が全ての出処の優先順位で解決した値）、束縛済みの値（app が実際に使う値）の 4 つ（どれも無ければ `true`）が 1 つでも食い違うと、方向・出処（system property・command line・追加の設定 file 等）を問わず起動しない。`SPRING_APPLICATION_JSON` の同名の key は値を見ずに拒否する。そのため、環境変数に書いた `false` が他の出処の値で黙って開に変わることは無い（文言は `deploy-runbook.md` §1.0 の「42 の実効値の検査」）。
- **`true` に戻す前の確認（省かない）**: DB の上で全ての開放単位が `OPEN`・`OPEN_PENDING_RESTART` でないことと、WARN `errorCode=FEATURE_AUTO_CLOSE_PENDING` が止まっていることを確かめる（確認の SQL と、残っていた時の対処は `ops/backup/runbooks/restore-cutover.md` §4.7 の 3）。総スイッチの閉鎖を DB に書けなかった開放単位は、その instance の memory の上でだけ閉じ、DB の行は `OPEN`・`OPEN_PENDING_RESTART` のまま残る。**DB に書けていない間に `true` へ戻すと、DB の値のまま、誰の操作も無しに開く**。DB の書込み経路の問題で総スイッチを使った時は、書けていないことがあるため、特に確かめる。
- **誤って `false` にして起動したときの代償**: 閉鎖が DB に書かれていれば、`FEATURE_ENABLEMENT_ALLOWED=true` に戻して再起動しても、**閉じた開放単位は 1 件も自動では開かない**。開いていた全ての機能を画面で 1 件ずつ開き直す必要があり、NF-05 は開いた後にもう 1 回の再起動と outbound の隔離の確認も要る。平時の task definition 更新では `FEATURE_ENABLEMENT_ALLOWED=true` を変えないこと。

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

### 4.10 NF-05 公開 API（`NF05_INBOUND`・`NF05_OUTBOUND`）

正本: `ops/security/runbooks/integration-hub-public-api.md`（DG-05 の草案 `.kiro/specs/integration-hub-public-api/dg-05-enablement-decision-draft.md` は当時の記録）。inbound と outbound は独立した最上位の開放単位である。

- **必要な鍵・配備設定と条件**:
  - 共通の鍵・設定: `INTEGRATION_HUB_PUBLIC_ID_KEY`・`INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION`（と鍵）・`INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER`・初回の起動から一貫した `INTEGRATION_HUB_BOUND_TENANT_ID`・接続の内容（許可する送信元 CIDR・信頼する中継・受信を許す相手・送信先・送る量と間隔等）。outbound はさらに `INTEGRATION_HUB_TRUSTSTORE_PATH`・`INTEGRATION_HUB_TRUSTSTORE_PASSWORD`・`integration.hub.provider.mode=HTTPS`。
  - **接続の内容の確認と指紋**: 開く操作の確認画面に、接続の内容（秘密でない値。truststore は SHA-256。鍵・password・path は出さない）を項目ごとに出し、「この内容で開く」の印を要する。確かめた内容の指紋（SHA-256 と正規形の版。`IntegrationHubConfigFingerprint`）を開放状態の行（`config_fingerprint`・`config_fingerprint_format`）に残し、内容そのものを履歴 `OPENED_CONFIGURATION` に残す。開いている NF05 の行に指紋が無いことは DB の CHECK（`ck_fe_state_fingerprint`）が拒む。起動の前・起動の境界・定期の評価で今の設定と照合し、違えば自動で閉じる。truststore を読めないだけなら、その起動・その評価の間だけ使えない。
  - そのほかの自動の条件: credential と暗号鍵の形・一意、専用 DB の構成と `bound-tenant-id`、CIDR の幅・中継・方式・送信先の検査、法人の未解決が無いこと。`NF05_OUTBOUND` を開く時だけ: 送信の停止の記録 `barrier.offRecorded`（`m_system_config` の `v1|OFF|0|<指紋>` と監査 `NF05_OUTBOUND_OFF`）。
  - **企業が開く前に確かめること**: 接続の内容が相手と取り決めた値であること、LB/WAF の送信元 rule と XFF、負荷、staging の実 network での TLS・XFF・WAF。`NF05_OUTBOUND` は、staging の実際の process で「開く → 全停止の再起動で `OPEN` → もう一度再起動しても `OPEN` で隔離が走らない」を確かめる（自動試験は同じ JVM の中の組立てで、実際の process の再起動の代わりにならない）。静止中の 503・法人の未解決による自動閉鎖を外部の相手へ知らせる（`deploy-runbook.md` §8）。
- **開は再起動で反映、閉は即時反映**:
  - 開く操作を実行すると `OPEN_PENDING_RESTART` になり、全停止での次の再起動で Spring context 生成前の JDBC 読取り（`IntegrationHubEnablementBootResolver`）が条件を検査してこの起動の開閉を決め、起動の後の反映（`IntegrationHubBootDecisionRecorder`。port を開く前）が法人未解決を検査して `OPEN` に遷移させる（条件不成立や法人未解決があれば app は止めず `AUTO_CLOSED` にする。`OPEN` を DB に書けなかった時は、その起動は閉じたまま WARN `errorCode=NF05_BOOT_RECORD_FAILED` を出し、定期の評価が `AUTO_CLOSED(NF05_RESTART_NOT_APPLIED)` を書く。開き直しは、開く操作と再起動のやり直し。`deploy-runbook.md` §5.5.1）。
  - 閉じる操作・自動閉鎖は `IntegrationHubRuntimeSwitch` により再起動なしで即時に効き、確定閉鎖後の未送信 outbound 行は DLQ `STARTUP_REVALIDATION_REQUIRED` へ移る（再開後は bulk replay で再検証して戻せる）。
- **接続の内容（truststore を含む）を変えるとき（再起動 2 回）**: 対象の方向を画面で閉じ、新しい設定・truststore を入れた task definition で **1 回目の再起動**（NF05 は閉で立ち上がり、新しい値が process に読まれる）→ 確認画面で新しい接続の内容を確かめて開く（`OPEN_PENDING_RESTART`）→ **2 回目の再起動**で `OPEN` にする（`deploy-runbook.md` §5.5.1）。
- **動いている間に別の内容で開き直された process**: その process は使えないまま（WARN `errorCode=FEATURE_JUDGED_ELSEWHERE`、gauge `integration_hub_outbound_ready` は 0）で、共有の開放状態を変えない。`deploy-runbook.md` §5.5.1。

## 5. 新しい入口・開放単位を追加するとき

1. 既存の開放単位へ入口を足す場合: `Feature` の該当単位へ画面 prefix・API prefix・静的 path・menu key を追加し、`FeatureSwitchRouteCoverageTest` の対象（`@Scheduled` は `GATED_SCHEDULERS` または理由付き `UNGATED_SCHEDULERS`）を更新する。
2. 新しい開放単位を足す場合:
   - `Feature`・`FeatureSwitchProperties`・`application.yml`・`application-test.yml` に定義を足す（`application-prod.yml` にはスイッチの placeholder を足さない）。
   - `FeatureEnablementCatalog.standard()` に開放単位・`KeyRequirement`・固有評価器の要否を登録する。足りない条件の案内（`FeatureConditionGuide`）と 4 言語の文を足す。
   - 配備の設定を画面の設定へ移す場合は、`FeatureEnablementCatalog.settingsOf`・`FeatureEnablementSettingRules` に足し、旧い名前を `FeatureEnablementProductionValidator.LEGACY_SETTING_RULES` と `infra/ecs/offline/validate-task-definition.ps1` の `$legacySwitchKeys` / `$legacySettingPrefixes` の両方を更新する（`FeatureEnablementLegacySettingTest` が両方の一致を検査する）。
   - 本書と `deploy-runbook.md` §1.7 B の表を更新する。
3. 検出の限界: NF service package を経由せず mapper・entity だけに依存する入口、`@EventListener`・`HttpSessionListener`・outbox の type 別処理、既存画面の JS から新たに NF API を呼ぶ導線は `FeatureSwitchRouteCoverageTest` が自動検出しないため、レビューで確認する。

## 6. 検証テスト

| テスト | 実行環境 | 内容 |
|---|---|---|
| `FeatureSwitchDefaultsTest` | Docker不要 | dev 既定 OFF、property 源での単一機能・親子 ON/OFF と不正真偽値の bind 失敗、test profile の既定、`application-prod.yml` が `source: database` で旧 placeholder を持たず prod で全 13 単位の旧変数が拒否されること |
| `FeatureEnablementCatalogCoverageTest` | Docker不要 | 全 13 `Feature` の目録登録、鍵・設定・評価器の一貫性 |
| `FeatureEnablementProductionValidatorTest` / `FeatureEnablementLegacySettingTest` | Docker不要 | prod での総スイッチ（原文の値と、環境変数・process の環境変数・実効値・束縛済みの値の食い違い）・源・運用値上書き・全旧変数と画面の設定へ移したか廃止した値の拒否、Java と `validate-task-definition.ps1` の拒否一覧の完全一致 |
| `ProductionTaskDefinitionTemplateTest` | Docker不要 | `task-definition.prod.json` と `validate-task-definition.ps1` の契約（`FEATURE_ENABLEMENT_ALLOWED`、`INTEGRATION_HUB_BOUND_TENANT_ID`、旧変数拒否、`privacy-trust` mount 制限） |
| `FeatureEnablementServiceH2Test` / `FeatureEnablementSettingChangeH2Test` / `FeatureEnablementPrivacySettingH2Test` | Docker不要（H2） | 管理者 1 名の開く・閉じる・設定の変更、内容の変化と条件の不成立の 409、手動閉鎖・親閉鎖による子の連動閉鎖、理由・監査・履歴・通知 |
| `FeatureEnablementEasyUnitsH2Test` / `FeatureEnablementNf02CalendarH2Test` | Docker不要（H2） | 固有の条件の無い単位と NF02 カレンダー条件・日の始まりの評価 |
| `LifecycleDualConfirmationEnablementConditionsTest` / `ImportCenterEnablementConditionsTest` / `PrivacyProductionConfigurationValidatorTest` / `IntegrationHubEnablementConditionsTest` | Docker不要（H2） | NF01 二者確認・NF06・NF07・NF05 の各評価器と画面の設定の読取り（prod 起動を止めないこと） |
| `FeatureSwitchFilterTest` / `FeatureSwitchMenuAndViewTest` / `FeatureSwitchSchedulerGateTest` / `FeatureSwitchRouteCoverageTest` / `FeatureSwitchChildTemplateRenderingTest` | Docker不要 | 404 遮断・メニュー非表示・scheduler no-op・登録漏れ/誤遮断の検出・子単位 OFF 時のテンプレート描画 |
| `FeatureSwitchServletContainerIntegrationTest` | Docker不要・実Tomcat | 実 Servlet container 上での未認証/管理者 404 同一性・header・filter 順 |
| `FeatureEnablementSchemaMySqlTest` / `IntegrationHubEnablementRestartMySqlTest` / `FlywayNf06ImportCenterMenuMigrationTest` | Docker必須（`-Pmysql-tests`） | V203→V204→V211 の移行・指紋の CHECK・履歴の追記専用 trigger、NF05 の再起動開放・即時閉鎖・未送信行隔離、V193 の権限 seed |
| `FeatureEnablementScreenBrowserTest` | 実Chrome（`-Pbrowser-tests`） | `/feature-enablement` の一覧・確認画面（条件・設定・NF05 の接続の内容・NF07 の今の状態）・開く・閉じる・設定の変更・履歴・375px・console error 0 件 |
