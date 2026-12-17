# 機能の開放を system 内で行う 設計

> **読み方（2026-12-17）**: 画面「機能の開放」は PR #695 で撤去した（2026-12-16。V223）。追加の機能は `production-launch/feature-switches.md` の機能スイッチ（既定 ON）で開閉する。本書は当時の記録で、節番号は code と試験が参照するため変えない。 本書が参照する `jp-pint-digital-invoice`・`data-migration-import-center`・`customer-success-service-desk`・`integration-hub-public-api` の仕様書フォルダは、機能の撤去（PR #695、2026-12-16）に伴い `.kiro/specs/` から削除した。本書のそれらに関する記述は当時の記録で、今の仕様ではない。

> **読み方（2026-12-17。#696・#701）**: 本書は当時の計画・記録であり、本文は変えていない。本文の「privacy-admin 2名以上」「hold の解除・policy の有効化は別人でなければならない（職務分離・SoD）」と読める記述は今の仕様ではない。2026-12-17 の利用者決定で privacy-admin は1名で運用でき、業務の中の二人の確認（hold の解除の要求者・発行者・承認者と開始者との分離、保存期間の規則の登録者と有効化者、envelope の申請者と承認者）は既定では求めない（設定 `PRIVACY_TWO_PERSON_RULE_ENABLED`、既定 `false`。`true` で従来の別人が必要な規則に戻る）。本人請求（DSAR）の二人の確認は変えていない。

- 状態: **実装済み（ENT-FE-C1〜C4）**。2026-11-30 に、今の動きだけを書く文書へ書き直した。申請・二人の承認・署名の登録・組・失効の設計（V203 の当時）と、review の指摘の対応表は、git の履歴（`90f60593` まで）にある。
- 要件は `requirements.md`（以下「要件」）、実装の記録は `tasks.md`。節の番号は code の Javadoc が参照するため変えない。廃止した節は「廃止」と書いて番号だけを残す。

## 0. 位置付け

機能の開閉を、配備の設定（環境変数）から DB の開放状態へ移す。開閉の判定窓口（`FeatureSwitches`）と、それを呼ぶ filter・ControllerAdvice・scheduler・service 層の gate は変えず、`FeatureSwitches` が読む源だけを差し替える。prod の起動時検査のうち機能の条件を見ていたものは、同じ判定を「条件の評価器」として再利用し、起動を止める代わりにその機能を閉じる。NF05 だけは bean の構成が起動時に決まるため、開ける変更を次の起動で反映する。開くのは管理者 1 名で、安全は、条件の自動の検査・確かめた内容の指紋・追記専用の履歴と監査・全ての管理者への通知・緊急の総スイッチで守る（要件 §2 の D-11〜D-14）。

## 1. 全体像

```
[画面 /feature-enablement] ──AJAX──> [FeatureEnablementApiController /api/feature-enablement/**]
                                          │
   ┌──────────────────────┬───────────────┼─────────────────────┬─────────────────────────┐
   v                      v               v                     v                         v
[OpenPreviewService]  [Service]      [SettingChangeService]  [QueryService]        [EvaluationService]
 内容の確認・操作の指紋  開く・閉じる・   設定の内容の確認・変更     一覧・詳細・履歴・再評価   起動時・定期の評価
                       自動閉鎖
   └──────────────────────┴───────┬───────┴─────────────────────┴─────────────────────────┘
                                  v
     [FeatureConditionRegistry] ── 開放単位ごとの評価器（起動時検査の判定を再利用）
                                  │
                                  v
  DB: t_feature_enablement_generation / _state / _setting / _event
                                  │ commit の後・世代の poll
                                  v
  [FeatureEnablementSnapshotHolder]（memory。AtomicReference）
                                  │
                                  v
  [DatabaseFeatureEnablementStateSource] ──> [FeatureSwitches#isEnabled] ──> filter・advice・scheduler・gate

  起動時: [IntegrationHubEnablementBootResolver]（EnvironmentPostProcessor。NF05 だけ）
          [FeatureEnablementStartupEvaluator]（SmartLifecycle。web server の前）
  定期:   [FeatureEnablementConditionScheduler]（@Scheduled＋@SchedulerLock。void）
  緊急:   FEATURE_ENABLEMENT_ALLOWED（配備の設定）
```

package は `com.ses.featureenablement`（service・mapper 以外の部品）とし、entity・mapper は既存の規約（`com.ses.entity`・`com.ses.mapper`）に置く。**`com.ses.privacy` は `com.ses.featureenablement.service` を参照しない**（設定の検査が `PrivacyDsarRules` を参照するため、逆向きは循環になる。文字の規則のように両方が使う物は `com.ses.common` に置く。`PrivacyFeatureEnablementDependencyTest`）。

## 2. データモデル（V203・V204・V211）

### 2.1 表の一覧

| 表 | 役割 | 更新 |
|---|---|---|
| `t_feature_enablement_generation` | tenant ごとの世代（変更の通し番号）。全ての書込みの最初に lock する | 更新あり |
| `t_feature_enablement_state` | 開放単位の現在の開放状態 | 更新あり（version の CAS） |
| `t_feature_enablement_setting` | 管理者が画面で変える設定（5 件） | 更新あり（version の CAS） |
| `t_feature_enablement_event` | 全ての遷移の履歴 | **追記専用**（`AppendOnlyMapper`＋trigger 2 件） |

- V203 が 9 表を作り、V204 が開放状態と設定を作り直し、履歴に `reason` を足し、V211 が申請・署名の 5 表と trigger 4 件を消した。既に適用した script は変えない。
- どの表も `deleted_flag` を持たない。時刻の列は `DATETIME(6)` で、JVM の時計（`AutoFillMetaObjectHandler.rowTimestamp(clock)`）で書く。`tenant_id` は設定の tenant（`OIDC_TENANT_ID`、未設定なら `default`）。

### 2.2 `t_feature_enablement_generation`

`tenant_id`（主キー）・`generation`・`updated_at`。書込みの transaction は、最初に「無ければ挿入、あれば排他 lock」の upsert（`lockRow`）と `FOR UPDATE` の読取りで世代の行を取り、変更があれば最後に 1 つ上げる。upsert は二つ目の書き手を排他 lock で待たせ、deadlock しない（MySQL の試験）。

### 2.3 `t_feature_enablement_state`

`(tenant_id, feature_key)` が一意。主な列: `state`・`version`・`opened_by`・`opened_at`・`open_reason`・`open_condition_summary`（条件の code と成否）・`config_fingerprint`（CHAR(64)）・`config_fingerprint_format`・`restart_applied_at`・`closed_reason`（VARCHAR(64) の code）・`closed_by`・`closed_at`・`unverifiable_since`・`unverifiable_reason`・`updated_at`。CHECK:

- 状態の値、開いている行は `opened_by`・`opened_at` を持つ、閉じた行は `closed_reason` を持つ、`OPEN_PENDING_RESTART` は NF05 だけ。
- `ck_fe_state_fingerprint`（V211）: 開いている（`OPEN`・`OPEN_PENDING_RESTART`）NF05 は `config_fingerprint` と `config_fingerprint_format` の両方を持つ。

V211 は、指紋の無いまま開いている NF05 の行があれば、世代を 1 つ上げ、履歴 `AUTO_CLOSED`（理由 `nf05.<方向>.configFingerprint.missing`）を残してから `AUTO_CLOSED` にし、その後に CHECK を足す。

### 2.4 `t_feature_enablement_request`（廃止）

申請の表。D-12 で廃止し、V211 が表ごと消した。

### 2.5 `t_feature_enablement_setting`

`(tenant_id, setting_key)` が一意。`setting_value`（VARCHAR(4000)。NULL は未設定）・`version`・`changed_by`・`changed_at`。値の形は code（`FeatureEnablementSettingRules`）が検査する。

### 2.6 `t_feature_sign_off`・2.6.1 署名の組・2.6.2 延長の記録（廃止）

D-12 で廃止し、V211 が表と trigger 4 件を消した。`m_pii_data_element` の 2 行（`FEATURE_SIGN_OFF_SIGNER_NAME`・`FEATURE_SIGN_OFF_DOCUMENT`）も消す。ただし、その element の保全（hold）が有効な tenant と、保全の記録の書込みが途中の tenant（pending）では残す（保全の対象を catalog から消さない。残した間は、孤児の清掃が保存名を解決できずに止まり、実体を消さない）。

### 2.7 `t_feature_enablement_event`（追記専用）

`subject_type`（`FEATURE`・`SETTING`・`SUBGATE`）・`subject_key`・`subject_id`・`event_type`・`from_state`・`to_state`・`reason_code`・`reason`（管理者が書いた理由。500 字）・`condition_summary`（条件の code と成否、設定の変更前・変更後、NF05 の接続の内容。JSON。長ければ `{"part":1,"parts":2,…}` の複数の行に分け、後で並べ直して全体を復元できる）・`actor_type`・`actor_user_id`・`correlation_id`・`generation`・`occurred_at`。

- 監査の記録として削除しない。MySQL の BEFORE UPDATE・DELETE の trigger（2 件）と `AppendOnlyMapper` が更新・削除を拒否する。
- 同じ内容（`reason`・`condition_summary` を除く）を INFO log `FEATURE_ENABLEMENT_EVENT` に出す。log の `reason=` は `reason_code` 列の値で、`reason` 列（自由記述）とは別である。
- 以前の `SIGN_OFF`・`BUNDLE`・`REQUEST` の行は消さない（画面は「以前の記録」）。

### 2.8 menu・権限・data element の seed

V203 の後半が menu `feature-enablement` を管理者だけへ付与する。`t_permission_group_action` には足さない。data element の 2 行は V211 が消す（2.6）。

### 2.9 条件の評価結果は永続化しない

開いた時の条件の code と成否だけを `open_condition_summary` と履歴に残す。定期の評価の結果は memory に持ち、画面に評価の時刻とともに出す。

### 2.10 H2 の同期と版番号の連動

H2 の schema（`schema-feature-enablement-h2.sql`・`engineer-schema-h2.sql`）は V203・V204・V211 を重ねた結果の定義を持ち、`FeatureEnablementSchemaContractTest` が一致を固定する。`LatestMigrationVersion`・RB の件数（versioned 204・SQL 203・trigger 69）・`FLYWAY_VERSION`（211）は版を足すたびに同じ変更で直す。V205〜V210 は並行する別の作業が使う番号で、V211 を適用した DB に後から足せない。

## 3. 判定層

### 3.1 源の切替え

`FeatureEnablementStateSource` の実装は、`PropertyFeatureEnablementStateSource`（dev・test。配備の設定）と `DatabaseFeatureEnablementStateSource`（prod）で、`app.feature-enablement.source` が選ぶ。prod は `database` 以外を起動の時に拒否する。画面の設定は `setting(key)` で snapshot から毎回読む。

### 3.2 snapshot

`FeatureEnablementSnapshot(generation, loadedAt, verifiedAt, masterAllowed, units, settings)`。`UnitView(state, version, unverifiableSince, closedReason, configFingerprintFormat, configFingerprint)`。期限（以前の `openUntil`）は持たない。

- `verifiedAt` は最後に DB を読めた時刻で、世代が変わらず読み直さなかった poll でも更新する。古さはこれで判定する。世代の行が無い（最初の書込みの前）は世代 0 として読めたものとする。
- `FeatureEnablementSnapshotLoader` は 3 回の照会（世代・開放状態・設定）で作る。書込みの transaction も、世代の行を lock した後に同じ loader で読み直し、条件の評価と指紋はその読直しで行う（memory の snapshot を使わない。READ COMMITTED）。
- 最初の読込みは `FeatureEnablementSnapshotHolder` の初期化で同期して 1 回行う（`FeatureSwitches` と起動時検査が読む前）。holder は `AtomicReference` で持ち、読取りは lock を取らない。

`DatabaseFeatureEnablementStateSource.isOpen(f)`:

```
s = holder.get()
if s == null or now - s.verifiedAt > maxStaleness: return false        // fail-closed（§12）
if !s.masterAllowed: return false
u = s.units[f]; if u == null or u.state != OPEN: return false          // OPEN_PENDING_RESTART は閉
if u.unverifiableSince != null: return false                           // 評価できない（全 instance で共有）
if overlay.contains(f): return false                                   // この instance の一時の閉鎖（書込み待ち等）
return true
```

### 3.3 反映（同じ instance・他の instance・古さ）

- **同じ instance**: 書込みの transaction に `TransactionSynchronization.afterCommit` を登録し、commit の後に snapshot を読み直して差し替える（要求の応答より前）。読み直しに失敗したら、変更した開放単位を一時の閉鎖にし、次の poll に任せる。
- **他の instance**: `FeatureEnablementSnapshotRefresher` が専用の thread で `app.feature-enablement.refresh-interval`（既定 5 秒）ごとに世代の 1 行を読み、変わっていれば snapshot を読み直す。`@Scheduled` を使わない（`app.scheduling.enabled=false` で scheduler を一括で止めた時に、全ての開放単位が古さで閉じないため。読むだけで書かない）。`SchedulingDisabledDrainTest` の既知の一覧に理由つきで足す（RB-QUIESCE の `BackupQuiesceTicker` と同じ扱い）。
- **古さ**: 最後に読めた時刻（`verifiedAt`）から `app.feature-enablement.max-staleness`（既定 60 秒、10 秒〜300 秒）を超えたら、全ての開放単位を閉とする。DB の状態は変えず、読めれば戻る。`refresh-interval`（既定 5 秒、1 秒〜30 秒）は `max-staleness` の半分より短いことを bind の時に検査する（`@Validated`。review P3-13）。
- **差替えの順**: 読込みは読み始めの順番を採り、後に読み始めた snapshot を差し替えた後は、それより前に読み始めた snapshot で上書きしない（poll の読込みが commit の前に始まり、commit の後の読直しより後に終わった時に旧い世代へ戻さない。実装 review rb-fe-a1 P2-3）。世代の値でなく読み始めの順で比べるのは、PITR の後（§13.1）や試験の rollback で DB の世代が小さくなっても読み直せるようにするため（DB の世代は commit の順に増えるため、後に読み始めた snapshot の世代は前のものより小さくならない）。
- **読めなかった読込みも障壁にする**（実装 review rb-fe-a1 1a4fd48d 差分 P3-N2）: 読込みが失敗したら、その読み始めの順番を「最後に差し替えた順番」として記録し、それより前に読み始めた読込みが後で成功しても差し替えない（commit の後の読直しが失敗した時に、commit の前に読み始めた poll の読込みが旧い状態を差し替えて一時の閉鎖 `REFRESH_PENDING` を外す二重故障の窓を閉じる）。一時の閉鎖は、失敗した読込みより後に読み始めた読込みがまだ差し替えていない時だけ付け、外すのは差し替えた時だけにする（順番の判定と付け外しは同じ lock の中）。失敗より後に読み始めた読込みは commit の後に照会したため、その commit を含む。
- 多 instance の版の失効は世代で行う（TTL ではなく版。TTL は古さの上限としてだけ使う）。現在は単一 instance（SRE-5）。

### 3.4 `FeatureSwitches` の変更

- `isConfiguredOn(feature)`（:90-97）を `source.isOpen(feature)` に置き換える。`isEnabled`（:61-69）の親との論理積と実行時条件はそのまま。
- `new FeatureSwitches(FeatureSwitchProperties)` は property の源で包んで残す（`new` で作る既存の試験のため）。
- `logStates`（:40-55）を、起動時に加えて snapshot の差替えで実効値が変わったたびに出す（`[機能スイッチ] 状態: …`。並びと形式は現行のまま。NF05 の 2 件を足す）。
- `Feature` に `NF05_INBOUND`・`NF05_OUTBOUND` を足す（prefix・menu は持たない。`FeatureSwitchFilter` は何も遮断せず、inbound の 404 は既存の `ExternalApiDisabledFilter` が行う）。`propertyName()` は `integration.hub.public-api.enabled`・`integration.hub.external-transport.enabled`、`environmentVariable()` は現在の名前を返す（旧い変数の拒否に使う）。`FeatureSwitchProperties.toggle` は NF05 の property を返す。`FeatureSwitchRouteCoverageTest`・`FeatureSwitchDefaultsTest` の一覧を直す。

### 3.5 `FeatureRuntimeCondition` の拡張

- 現在の `satisfied()` に加えて、既定の method `Optional<String> unsatisfiedReason()` を足す（画面と log の理由の code）。実装は NF05 の起動時の値の条件（`IntegrationHubBootConditions`）だけ。
- 一時の閉鎖は 2 層にする（review P2-2）:
  - **共有**: 開放状態の行の `unverifiable_since`（DB）。評価できない状態を全ての instance が snapshot で同じに閉じる。始まりの時刻から自動閉鎖までの時間を数えるため、再起動と ShedLock の持ち主の移動で数え直しにならない。
  - **instance の memory**（`FeatureEnablementOverlay`。`DatabaseFeatureEnablementStateSource` が snapshot と一緒に見る。開放単位ごとの理由の集合）: `unverifiable_since` を DB に書けない間の評価できない状態と、**自動閉鎖の書込み待ち**（`AUTO_CLOSE_PENDING`。sticky: 条件の成否に関係なく、DB に `AUTO_CLOSED` を書けるまで外さない）。後者は DB に書けない間だけの状態で、同じ DB に書けない他の instance も開く遷移はできない。
- NF05 の法人の未解決は、port を開く前の `FeatureEnablementStartupEvaluator` で判定し、`AUTO_CLOSED` にする（`ApplicationReadyEvent` を使わない。review P3-5。§9.2。段階 D の実装は同じく port を開く前の `IntegrationHubBootDecisionRecorder`。§9.6）。

### 3.6 hot path の性能

- filter・ControllerAdvice の 1 回の判定は、`AtomicReference` の読取り・Map の参照・overlay の集合の参照だけで、DB の照会は 0 回（要件 FE-AC-006-02 を照会の数で固定する）。

## 4. 条件の評価器

### 4.1 目録（`FeatureEnablementCatalog`）

code の正本。開放単位ごとに、親、`restartRequired`（NF05 だけ true）、`privacyUnit`（NF07 の 2 件。§11.3）、固有の評価器の要否、鍵の一覧（名前と設定 key。値は持たない）、出処、副入口（NF07 保持・保全の 3 件）を持つ。条件の code ごとに、開放の時だけの条件（NF02 の暦）・開放の遷移の前提（NF05 outbound の `barrier.offRecorded`）と、評価できない類の分類を持つ。`settingsOf(feature)` が関係する設定の key、`hasConfigFingerprint(feature)` が接続の内容の指紋を持つか（NF05）を返す。署名の種別・組は持たない（廃止）。

### 4.2 interface

`FeatureConditionEvaluator`: `features()`・`evaluate(feature, context)`（DB へ書かない。例外は呼出し側が `UNVERIFIABLE` にする）・`evaluateOpening(...)`（開く操作と内容の確認。条件と、NF05 の接続の内容を同じ読取りから作る）・`openingInformation(...)`（条件ではない今の状態。確認画面に出す）・`refreshRemote(feature)`（外部への検査を新しくする）・`judgedElsewhere(feature, context)`（この process では判定せず他の process に任せるか）・`evaluatorName()`。

`FeatureConditionCheck`: `code`・`category`（`MASTER`・`PARENT`・`AUTO`・`SECRET`・`SETTING`・`ADVISORY`）・`scope`（`CONTINUOUS`・`OPEN_ONLY`・`OPEN_TRANSITION`）・`status`（`SATISFIED`・`UNSATISFIED`・`UNVERIFIABLE`・`NOT_APPLICABLE`）・`detailCodes`。`Purpose` は `STARTUP`・`BOOT_PENDING`・`PERIODIC`・`OPEN`・`DISPLAY`。

- `code` と `detailCodes` は固定の文字列。値・digest・username・例外の本文を含めない。
- `ADVISORY` は助言だけで、開閉を左右しない（NF10 の scheduler 無効）。
- `OPEN_ONLY` の check は `Purpose.OPEN` の時だけ成否を開閉の根拠にする。それ以外の評価で外れても自動閉鎖・一時の閉鎖にせず、警告（§7.5）として扱う。
- `OPEN_TRANSITION` の check は `Purpose.OPEN`・`BOOT_PENDING` の時だけ判定する。開いた後に barrier が `QUARANTINING`・`ON` へ進むのは正常のため。
- **評価できない類**: 目録が code の型を持ち、registry は評価器が `UNSATISFIED` で返した check でも、code がこの類なら `UNVERIFIABLE` に直す。
- `remoteChecksAllowed=false`（世代の lock を持つ transaction の中の評価）では、Journal の権限の再検査・truststore の読取り等の外部への検査を行わず、最後の結果（memory）を使う（lock を持ったまま外部を待たない）。開く操作と内容の確認は、lock を取る前に対象の開放単位の `refreshRemote` を呼ぶ。設定の変更は呼ばない（新しく開かない）。
- `FeatureConditionRegistry` は全ての評価器を集め、共通の評価器（§4.3）と固有の評価器の結果を並べる。評価器の例外は `evaluator.unverifiable[<評価器の名前>]`、固有の評価器を要するのに無ければ `evaluator.missing` の `UNVERIFIABLE` にする。

### 4.3 共通の評価器

`MasterSwitchConditionEvaluator`（総スイッチ。§10）、`ParentConditionEvaluator`（親が `OPEN`）、`SecretPresenceConditionEvaluator`（鍵の有無。値は返さない）、`CommonFeatureConditionEvaluator`。署名の評価器は**廃止**。

### 4.4 起動時検査の判定の再利用

起動時検査の class に `FeatureConditionEvaluator` を実装させ、`validate` が使っている検査の method をそのまま呼ぶ（条件の写しを作らない）。起動時の `validate` は、prod でも機能の条件では例外を投げず log だけにする。検査の class が `@Profile("prod")` の場合、評価器も prod にだけある。dev・test で DB の源を使う試験は、試験用の評価器を与える（`FeatureEnablementTestConfiguration`）。

### 4.5 操作の指紋と、条件の案内

- `FeatureOpenFingerprint`: 内容の確認と実行で、単位・状態の版・親の状態・関係する設定の値・条件の code と成否・NF05 は接続の内容の指紋から、決まった並びの SHA-256 を作る。実行の時に、世代の行を lock した後の読直しから作り直して照合し、違えば 409 `CONTENT_CHANGED`。NF07 の操作の指紋は設定の値から作るため監査に書かない。
- `FeatureConditionGuide` が、条件・閉じた理由の code を画面の区分へ写す。区分ごとに「何が足りないか」「誰が何をすればよいか」と直す画面（`FeatureConditionScreen`。機能・設定の 2 つの tab と、実在する他の画面）を 4 言語で持つ。`FeatureConditionGuideTest` が、main の条件の code に区分の無いものが無いことを走査する。
- `FeatureConditionTrace`: 条件・状態のために開けなかった時（内容の変化・条件の不成立・総スイッチ・既に開いている・源が property・並行の変更）と、内容の確認・詳細で足りない条件がある時に、INFO log `FEATURE_ENABLEMENT_CONDITION operation=… feature=… outcome=… failing=[code=status(…)] reasons=[…] reference=<番号>` を 1 行出す（値・氏名・理由を書かない）。画面は 409 と 5xx の時だけ番号を出し、400・403 では出さない。

## 5. 開く・閉じる・設定の変更

### 5.1 lock の順と transaction

全て READ COMMITTED（`WriterIsolationPolicyTest`）。lock の順は、世代の行 → 開放状態の行（`Feature` の順。対象・親・子）→ 設定の行 → barrier の行（NF05 outbound を閉じる時）→ 監査・履歴。`sys_user` を lock しない。管理者の継続性 guard（§14）は、利用者の行の後に世代の行を取り、その後に新しい行を待たない。

### 5.2 内容の確認（`POST /units/{key}/open-preview`）

`FeatureEnablementOpenPreviewService`。行為者を確かめ、`refreshRemote` の後に、読み直した状態から条件を評価し、関係する設定の値・接続の内容（NF05）・今の状態（NF07）・操作の指紋を返す。状態を変えない。開いている開放単位の内容の確認は、共有の評価結果に書かない。

### 5.3 開く（`POST /units/{key}/open`）

本文: `expectedVersion`・`operationFingerprint`・`reason`・`acknowledged`・`configurationAcknowledged`（NF05）。順序は要件 FE-RQ-003。結果は値で返し（`OPENED`・`CONTENT_CHANGED`・`CONDITIONS_UNSATISFIED`）、API が 409 にする。`OPENED` の履歴の後に、NF05 は接続の内容を `OPENED_CONFIGURATION`（1 行以上）に残す。監査の失敗は全体を rollback する。

### 5.4 却下・取下げ・期限切れ（廃止）

### 5.5 閉じる（`POST /units/{key}/close`）と自動閉鎖

閉じる: 管理者 1 名、`expectedVersion`・理由の区分（`MANUAL_*`。必須）・自由記述の理由（任意）。子を同じ transaction で `AUTO_CLOSED(PARENT_CLOSED)` にする。開放単位を閉じる全ての経路（手動・自動・親・総スイッチ）は `FeatureEnablementWriteSupport.closeUnit` を通り、閉鎖の hook（`FeatureEnablementClosureHook`。NF05 outbound は barrier を OFF に書き直す）を呼ぶ。自動閉鎖は、読んだ時に開いている行だけを閉じる（開いていなければ何もしない）。

### 5.6 設定の変更（`POST /settings/{key}/preview`・`PUT /settings/{key}`）

`FeatureEnablementSettingChangeService`。値の形の検査（400）→ 内容の確認（変更前・変更後・方向 `WIDEN`／`NARROW`／`SET`／`CLEAR`／`SAME`）→ 実行（`expectedVersion`・理由・確認の印）。世代の行を lock した後に、開いている機能の必須の設定を空にしていないか等（409 `settingRequiredWhileOpen`）を確かめて書き、履歴 `CHANGED`（長い名単の増減は `CHANGED_DETAIL` に分ける）・監査・通知を残す。NF07 の 3 件は privacy-admin だけが変え、値と理由は履歴の行にだけ残す。総スイッチが閉じている間・property の源では 409。

## 6. 署名の登録と確認（廃止）

6.1〜6.6（文書の保存・file の登録・種別ごとの検査・失効と差替え・個人データの消去）は廃止し、code・画面・job ごと撤去した。`FileKind` から `FEATURE_SIGN_OFF` を除いた。古い metadata の行に残る種別の名前は `FileStorageServiceImpl` が拒む（`RETIRED_DEDICATED_KINDS`。汎用の取得と再検査は 403）。server が作る種別の判定は `FileKind#isServerGeneratedOnly` だけになり、撤去した種別を除く全ての種別で以前の `isDedicatedPathOnly` と等価である（`FileStorageServiceImplTest`）。孤児の清掃は、有効な metadata の行のある実体を飛ばす（`FileSecurityMetadataReferenceProvider`。`RetiredFileKindCleanupH2Test`）。

## 7. 条件の継続評価

### 7.1 起動時

`FeatureEnablementStartupEvaluator`（`SmartLifecycle`。web server の lifecycle より前の phase）: snapshot を読み、開いている開放単位を `Purpose.STARTUP` で評価する。成り立たなければ `AUTO_CLOSED`（理由の code）、総スイッチが閉なら全てを `AUTO_CLOSED(MASTER_SWITCH_CLOSED)`。DB に書けない場合は、自動閉鎖の書込み待ちで閉じ、定期の評価が書込みを再試行する。起動の log に開放単位ごとの結果（code だけ）を出す。

### 7.2 定期

`FeatureEnablementConditionScheduler`（`void`。`@SchedulerLock`）:

- `evaluateAll()`: `app.feature-enablement.evaluation-interval`（既定 5 分）ごと。開いている開放単位と副入口を評価し、自動閉鎖の書込み待ちを再試行する。
- `evaluateAtBusinessDayStart()`: JST 0:00 の直後。加えて、開放の時だけの条件（NF02 の暦）の期限の接近と喪失の警告、日の始まりの拡張点（DSAR が閉じている間の未完了の請求の通知）。

scheduler が無効（`app.scheduling.enabled=false`）の間は動かない。署名の消去の job（`FeatureSignOffPurgeScheduler`）は**廃止**。

### 7.3 照会の数（定期の評価 1 回あたりの目安）

共通（総スイッチ・親・鍵・設定）は snapshot と memory から（0）。NF02 は暦 1（日の始まりだけ）、NF01 二者確認は証跡種別 2（索引を使えず 2 表を走査する。行数が 10 万を超える時は見直す）、NF06 は権限 1・法人 1、NF05 は barrier 1・法人の未解決 約 20（60 秒だけ両方向で共用）・truststore の読取り、NF07 は group と人数 数本・Journal の再検査（間隔の下限 10 分）。

### 7.4 自動閉鎖の処理

- `UNSATISFIED`（継続の条件）: 直ちに overlay に「自動閉鎖の書込み待ち」を置いて実効値を閉じ、transaction で `AUTO_CLOSED` を書き、書けたら外す。書けなければ置いたまま、次の周期に**条件の成否に関係なく**書込みを再試行する（WARN `errorCode=FEATURE_AUTO_CLOSE_PENDING`）。
- `UNVERIFIABLE`: `unverifiable_since` を書いて全ての instance で閉じる（書けなければこの instance の memory）。評価の間隔の 3 倍続いたら `AUTO_CLOSED(EVALUATION_UNVERIFIABLE)`。届けば戻す。
- **判定を他の process に任せる場合**（NF05 の、起動の後に別の接続の内容で開き直された process）: 自動閉鎖・評価できない状態の記録・回復のどれも書かず、評価のたびに WARN `errorCode=FEATURE_JUDGED_ELSEWHERE feature=…` を出す。全ての process がこの状態だと、開放状態は開のまま、どの process でも使えず、条件も判定されないため、この WARN を監視する。
- 自動閉鎖は開いている時だけ閉じる。古い判定の自動閉鎖と開く操作が並行した時は世代の行で直列になり、後の操作の状態に落ち着く（閉じる側に倒れる。MySQL の試験で固定）。

### 7.5 通知・metric・log

- 通知（有効な管理者全員。dedupe key は事象ごと）: 開いた・再起動待ちで開いた・手動の閉鎖・自動閉鎖・総スイッチによる閉鎖・設定の変更・開放の時だけの条件の期限の接近と喪失・副入口の閉鎖と再開・利用者が管理者の role を得たこと。題と本文は業務の言葉。webhook には題と案内だけを送る（理由・値・code を送らない）。NF07 の通知に値と理由を書かない。
- metric: `ses_feature_enablement_open{feature}`・`ses_feature_enablement_state{feature,state}`・`ses_feature_enablement_auto_closed_total{feature,reason}`・`ses_feature_enablement_snapshot_age_seconds`・`ses_feature_enablement_master_allowed`。NF05 outbound は `integration_hub_outbound_ready`（実際に送れるか）。
- log: WARN `errorCode=FEATURE_AUTO_CLOSED`、WARN `errorCode=FEATURE_AUTO_CLOSE_PENDING`、WARN `errorCode=FEATURE_JUDGED_ELSEWHERE`、ERROR `errorCode=FEATURE_ENABLEMENT_MASTER_CLOSED`、WARN `errorCode=FEATURE_ENABLEMENT_SNAPSHOT_STALE`、INFO `FEATURE_ENABLEMENT_EVENT`、INFO `FEATURE_ENABLEMENT_CONDITION`。

## 8. 各機能の改修点

### 8.1 容易な 7 件（NF01・NF02・NF02 顧客ポータル・NF03・NF03 資格番号・NF04・NF10）

目録の行だけ。固有の評価器は、NF02 の `WorkCalendarConditionEvaluator`（本日を含む全社共通の暦。`OPEN_ONLY`。照会の失敗は `calendar.companyWide.unverifiable` の `UNVERIFIABLE` を返し、これも開放の時だけの条件）、NF02 顧客ポータルの `PortalVisibleSinceConditionEvaluator`（公開範囲の値の形。未設定でよい）、NF10 の `SchedulingConditionEvaluator`（助言）。

### 8.2 NF01 二者確認

`LifecycleDualConfirmationEnablementConditions`: 証跡種別の許可値の外の行が 0 件（バイト列の比較。継続の条件）。閉鎖の警告（有効な DUAL テンプレートの件数）。Privacy の参照の検査は**廃止**。

### 8.3 NF06

`ImportCenterEnablementConditions`: 取込元の名単（`ImportAdmissionPolicy`・`ImportAdmissionSettingSource`。prod は設定、dev・test は property）・行参照の鍵・`import.metadata.manage`・単一法人。複数の違反は 1 つずつの条件として全て返す。admission port（`ApprovedSourceImportAdmissionPort`）は同じ名単を要求のたびに読み、token を名単の指紋へ束縛する。決定 ID・digest・署名は**廃止**。

### 8.4 NF02 の公開範囲

`PortalServiceRequestVisibilityPolicy` は、DB の源では設定を毎回読む（解釈の結果は値の文字列を key に 1 件だけ cache。解釈できなければ portal 起票だけ）。年は 2000〜2100。property の源は構築時に解釈する。

### 8.5 NF07（保持・保全・DSAR・副入口）

1. **設定の源**: `PrivacyDsarSettingSource`（prod は snapshot、dev・test は property）。規則は `PrivacyDsarRules`（画面の検査・開く条件・業務の読取りが同じ規則）。`PrivacyDsarSettings` は使えない値を未設定にする。
2. **評価器**: `PrivacyProductionConfigurationValidator`（prod）。group の許可・拒否の形、privacy-admin の有効な OIDC の管理者 2 名以上、他 group の許可行、DSAR の 3 つの設定と provider、保持・保全の Journal の開放の条件の結果。確認画面に今の状態（`FeatureOpeningInformation`）を出す。
3. **Journal**: `protectionResult`（hold の効力。reader でも可。開閉と無関係）と `enablementResult`（開放の条件。appender）を分ける。`reverify()` の間隔の下限は `app.feature-enablement.journal-reverify-interval`（既定 10 分）。
4. **trust**: `PrivacyTrustStartupValidator` は開閉に関係なく構造を検査し、`PrivacyTrustStructureState` が REL・REG の gate と副入口の条件に使う。起動は止めない。
5. **決定の期間の監視（`PrivacyDecisionWindowMonitor`）・承認の値の源（`PrivacyApprovalSource`）・決定の束縛（`PrivacyDecisionBinding`）は廃止**。
6. **副入口**: `SubgateMonitor` が定期の評価のたびに、親の開放単位と固有の条件（`PrivacySubgateConfiguration` の 3 件）で判定し、成否の変化を履歴・監査・通知・WARN `errorCode=FEATURE_SUBGATE_*` に残す。条件の部品が無い副入口は閉。条件が戻れば自動で開く（D-4 の例外。3 件とも利用者が確認した。要件 §2 の D-10）。
7. **hold の解除の規則**: 発行者・承認者と開始者の分離は、業務の中の人の分離なので、prod では設定に依らず常に求める（`PrivacyHoldDecisions`。生成の既定も固定する側）。開始者が不明の時の扱いだけ配備の設定で変えられ、緩めていれば起動の WARN と確認画面に出す。
8. **見せる範囲**: NF07 の設定の値・開いた理由・変えた理由・閉じた説明は、privacy-admin でない管理者・監査・通知・log に出さない。
9. **変えないもの**: hold の gate が開閉と独立に効くこと、Journal の event の形と V1 の検証（`REQUEST_DOMAIN` は V2。V1 と混ぜて照合する）、本人請求の記録の形、業務の中の二人の確認。

### 8.6 NF05

§9。

## 9. NF05: 開けるのは次の起動、閉じるのは即時

### 9.1 起動の前の読取り（`IntegrationHubEnablementBootResolver`）

- `EnvironmentPostProcessor`（`META-INF/spring.factories`。`ConfigDataEnvironmentPostProcessor.ORDER + 10`）。`spring.datasource.url` が `jdbc:mysql:` の時だけ読む（他は `READ_FAILED`）。接続は 1 本、接続・socket・照会の timeout は 5 秒、read only、pool を作らない。
- 読むもの: 総スイッチ、NF05 の 2 行の開放状態（版と、開いた時の接続の内容の指紋を含む）、barrier の行、`OPEN_PENDING_RESTART` の outbound の時だけ `NF05_OUTBOUND_OFF` の監査の有無（`reference_type='NF05'` を付けて `idx_auditlog_reference` を使う）、保存期間の対象の表の `LIMIT 1` の有無。**署名の表は読まない（無い）**。
- 判定は `IntegrationHubEnablementDecision.decide(BootInputs)`（普通の値を入力にする純粋な関数）で、評価器と共用する（写しを持たない）。truststore は outbound の行が開いている時だけ、1 度だけ読む。
- 結果は property source `app.feature-enablement.nf05-boot.<方向>.*`（`result`・`state`・`version`・`config-fingerprint`・`config-fingerprint-format`）と `integration.hub.*.enabled` に書く。結果は `OPENED`・`CLOSED:<code>`・`UNVERIFIABLE:<code>`・`READ_FAILED`・総スイッチの閉。`UNVERIFIABLE`（truststore を読めない等）は状態を変えず、この起動の間だけ閉じる。

### 9.2 起動の後の反映（`IntegrationHubBootDecisionRecorder`）

`SmartLifecycle`（barrier の初期化の後、port を開く前）。起動の前に読んだ状態と版が lock の後も同じ時だけ遷移させる（`IntegrationHubBootDecisionWriter`。READ COMMITTED）。`OPEN_PENDING_RESTART` → `OPEN`（`RESTART_APPLIED`）。成り立たなければ `AUTO_CLOSED`。法人の未解決は `AUTO_CLOSED(LEGAL_ENTITY_UNRESOLVED)`。評価できないだけなら履歴 `BOOT_UNVERIFIABLE` だけ。`RESTART_APPLIED` を書けない時は自動閉鎖の書込み待ち（`NF05_RESTART_NOT_APPLIED`）にし、WARN `errorCode=NF05_BOOT_RECORD_FAILED` を出す。

### 9.3 閉じる（即時）

- `IntegrationHubRuntimeSwitch` が「起動時の値 AND 実効値」で判定する。inbound は 404（backup 静止中だけ 503）。outbound の閉鎖は、**一時**（開放状態は `OPEN` のまま）と**確定**（`AUTO_CLOSED`・手動・総スイッチ・書込み待ち）を分ける: 一時は producer が積み続け、worker は claim を止めるだけ。確定は producer が積まず、処理中は `KILL_SWITCH`、未送信は barrier の定期の処理が DLQ `STARTUP_REVALIDATION_REQUIRED` にする。
- 閉鎖の transaction が barrier の行を `v1|OFF|0|<指紋>` に書き直し、`NF05_OUTBOUND_OFF` を監査する。commit の後に memory の `ready` を外す（barrier の monitor を取らない）。`continueRecovery` は先に runtime switch を見て、閉じていれば初期化の再試行もしない。
- **起動の後に別の接続の内容で開き直された process**: 起動の時に開いた process の指紋と、開放状態の行の指紋が違えば、その process の実効値だけを閉じる（`IntegrationHubBootConditions`。理由 `nf05.boot.superseded`）。共有の状態は変えない（§7.4）。配備の設定が開き直した内容と同じなら次の起動で開き、違えば起動の前の照合で自動で閉じる。
- gauge `integration_hub_outbound_ready` は `isReady()`（`ready`・稼働・実行時の判定）を出す。

### 9.4 outbound の barrier と接続の内容を変える手順

- 規則: 初回の起動から全ての起動で同じ `INTEGRATION_HUB_BOUND_TENANT_ID` を設定する。outbound が閉の起動のたびに barrier が OFF の記録を書く。
- 条件を 2 つに分ける: 継続の条件（行の tenant の指紋が `sha256(現在の bound-tenant-id)`）と、開放の遷移の前提（phase が `OFF` で `NF05_OUTBOUND_OFF` の監査がある。`OPEN`・`BOOT_PENDING` の評価だけ）。既に `OPEN` の再起動は OFF を要求しない（ON→ON で queue を保つ）。
- 接続の内容を変える時は、閉じる → 新しい設定で再起動 → 確認画面で確かめて開く → 再起動（再起動は 2 回。RB §5.5.1）。
- 起動の境界の安全網が「評価できない」だけで閉じた起動は、状態を `OPEN` のまま残すが、barrier は OFF の起動として共用の行を OFF に書く。次の起動は隔離を経て、その間の未送信は DLQ になる（RB §8）。

### 9.5 `IntegrationHubProductionEnablementPolicy` と起動の境界

検査する方向と、残した指紋（`IntegrationHubStoredFingerprints`）を引数で受ける純粋な検査。違反は固定の code（64 文字以内。`closed_reason` に入る）と文言の組。DB の源の prod では、起動の境界の検査（`IntegrationHubExternalApiProperties#validateBoundaries`）は、開閉に依る違反があれば例外にせずその方向を閉じて code を残す（安全網。通常は起きない）。開閉に依らない違反（STUB・LOOPBACK 等）は起動を止める。outbound が閉の時の mode は MOCK か HTTPS。property の源は最初の違反で起動を止める。

### 9.6 接続の内容の指紋（`IntegrationHubConfigFingerprint`。ENT-FE-C2・C2b・C4）と細部

- 正規形 v2（`nf05-integration-hub-inbound-v2`・`nf05-integration-hub-outbound-v2`）。inbound は `bound-tenant-id`・`allowed-client-cidrs`・`trusted-proxies`・`forwarded-header`・`approved-inbound-providers`・`unauthenticated-audit-max-per-minute`、outbound は `bound-tenant-id`・`provider-mode`・`allowed-destinations`・`truststore-type`・truststore の SHA-256・`batch-size`・`fixed-delay-ms`。決定 ID は含まない。
- 確認画面の内容（`IntegrationHubConfigurationItems`）・条件・指紋は、truststore を 1 度だけ読んだ同じ読取りから作る（`evaluateOpening`）。作れなければ `configuration.unavailable`（開けない）。
- 指紋を読む箇所は 3 つ（起動の前・起動の境界・評価器）だけで、`IntegrationHubFlagReadGuardTest` が公開の定数・getter・列名・method 参照を走査する。
- 全社で 60 秒だけ共用する法人の未解決の結果は、開く操作で古い結果を使っても、次の起動の反映が照会し直すため未解決のまま開くことは無い。
- NF05 の保存期間の purge は、NF05 を一度でも開いたか対象の表に行があれば、閉じた後の起動でも作る。
- DG-05 の決定 ID・承認 digest・署名と、その旧い設定（`INTEGRATION_HUB_(INBOUND|OUTBOUND)_(DECISION_ID|APPROVAL_DIGEST)` 等）は**廃止**し、prod では置くと起動しない。許可する送信元・送信先の一覧は配備の設定に残す。

## 10. 緊急の総スイッチと旧い変数

- 総スイッチ `FEATURE_ENABLEMENT_ALLOWED`（既定 `true`。原文の `true`／`false` だけ）。prod は、環境変数・process の環境変数・実効値・束縛済みの値の 4 つが食い違えば起動しない（`FeatureEnablementProductionValidator`。port を開く前）。
- 閉の時: snapshot の `masterAllowed=false`（最初の要求から閉）、boot resolver は NF05 を閉、起動時の評価が開いている全てを `AUTO_CLOSED(MASTER_SWITCH_CLOSED)`、開く操作と設定の変更は 409、閉じる操作と閲覧は可。ERROR log と gauge。閉鎖が DB に書かれていれば、開に戻しても自動では開かない。書けなかった開放単位は書込み待ちで DB の行が `OPEN` のまま残り、その間に開に戻すと、誰の操作も無しに開く（戻す前の確認は `restore-cutover.md` §4.7 の 3）。
- 旧い変数は 2 種類で判定する: 開閉の変数は目録の全 13 開放単位から作る一覧と完全一致、画面の設定へ移したか廃止した値は `LEGACY_SETTING_RULES`（正規化した名前の前方一致）。値に依らず拒否し、変数名だけを出す。`PRIVACY_DSAR_IDENTITY_RULE_REF` も拒む（ENT-FE-C3b）。名簿は減らさない。運用値（`PRIVACY_DSAR_DEADLINE_WARNING_DAYS`・Journal・trust・行参照の鍵・NF05 の許可の一覧等）は、どの行の名前でも始まらないように名前を選ぶ。
- 運用値の上書き（`APP_FEATURE_ENABLEMENT_*`、総スイッチ以外の `FEATURE_ENABLEMENT_*`）も prod では拒む。
- `validate-task-definition.ps1` は同じ名前を両 phase（`environment`・`secrets`・`SPRING_APPLICATION_JSON`）で FAIL にし、Java の一覧との一致を `FeatureEnablementLegacySettingTest` が固定する。

## 11. 安全

### 11.1 管理者 1 名で開くことの限界と緩和

侵害された管理者口座は、条件の揃った機能を開ける。緩和は、(1) 操作のたびの全ての管理者への通知・追記専用の履歴・必須の監査、(2) 行為者の session の制限（§11.2）、(3) 条件の自動の検査（技術の前提が無ければ開けない）、(4) 1 名で即時に閉じられること、(5) 緊急の総スイッチ。利用者が管理者の role を得た時（作成・role の変更・再有効化）は、有効な管理者全員へ通知する（宛先は遷移の transaction の中で決め、送付は commit の後）。業務の中の二人の確認は別に残り、system が同じ人を拒む（要件 §4）。RB §5.6。

### 11.2 session の種別（推奨: break-glass と bootstrap は不可）

- 判定: OIDC の session（`OAuth2AuthenticationToken`＋`OidcLoginUser`）で、IdP が MFA を保証した login（`OidcLoginUser.isMfaAssured`。`OidcLoginUserService.hasMfaAssurance` が、ID token と UserInfo を合わせた claim（`DefaultOidcUser`。同じ名前は ID token の値が優先し、ID token に無い名前は UserInfo の値になる）の `amr`／`acr` を設定の許可値と照合した結果を、login の時に主体へ持たせる。`amr` と `acr` は別々に判定し、読めない形（`"amr": null` 等）の claim はその claim だけを無いものとして扱い（WARN。値は出さない）、もう片方を見る。どちらも読めない・一致しない時だけ「保証なし」になり、例外のまま 500 にしない（fail-closed）。許可値は環境変数 `OIDC_ACCEPTED_MFA_AMR`・`OIDC_ACCEPTED_MFA_ACR` で与える。RB §1.0）、break-glass の incident の属性が無い（`BreakGlassService.INCIDENT_ID_ATTRIBUTE`）、bootstrap の session でない（`ProductionBootstrapMode.isBootstrapSession` :328）、username が break-glass の名前でない（`OidcSecurityProperties.isBreakGlassUsername` :67）。先例は `PwaRestoreAuthorizationService.supportsPasswordReauthentication` :91-99。prod 以外は local の form login（`LoginUser`）も許す。
  - **MFA の根拠は IdP の保証で、local の第二要素の証拠ではない**（独立再確認 A-P1-1 の訂正。以前の本節は local の TOTP の印を指定していた）。local の第二要素の証拠（session の `MfaSessionEvidence`。ENT-AUTH-D）を置くのは `SecondFactorLoginService` だけで、local の第二要素が要る主体（break-glass、bootstrap の最中等）の確認に成功した時に限る。OIDC の login は IdP の `amr`／`acr` を確かめるだけで証拠を置かないため、証拠を要求すると prod では開く・閉じる・設定を変える操作が誰にもできない（local の form login・break-glass・bootstrap は別の規則で拒否する）。
  - prod は起動時検査（`ProductionSecurityConfigurationValidator`）が `app.security.oidc.require-mfa-assurance=true` を必須にし、許可値（`amr`・`acr`）の両方が空、または多要素を意味しない値（RB §1.0）を含むなら起動を止め、保証の無い login は `oidc_mfa_assurance_missing` で成立しない。したがって prod で成立した OIDC の主体は全て保証を持つ。保証を要求しない設定（prod 以外）で `amr`／`acr` が許可値に一致しなかった login は「保証なし」の主体になり、行為者になれない。
  - 保証は session の属性ではなく認証の主体に持たせる（後から変えられない。同じ browser で別の主体が login しても引き継がれない）。session を直列化して復元する経路は無く（`PersistentSessionService` は session の hash と利用者 ID だけを DB に持つ）、主体を作り直す箇所も `OidcLoginUserService` だけ。
  - 固定する試験: `FeatureEnablementActorPolicyTest`（主体は実際の `OidcLoginUserService` の経路で作る。session に印を手で立てて通す形は使わない）、`FeatureEnablementProductionSessionIntegrationTest`（`prod` の profile の実際の filter の鎖で、IdP が MFA を保証した OIDC の管理者の参照・操作が通り、break-glass の username・bootstrap の session・保証なしの主体が 403 になる）。
- 有効な管理者の判定は要求ごとに DB から読み直す（`SecurityContextCallerContextProvider.isCurrentActiveAccount` :130-139 と同じ: role・`status`・未削除・`locked_until`・tenant）。
- **break-glass を不可にする理由**: break-glass は IdP が使えない時の限られた操作のための口座で、incident の許可 action は 1〜20 の既知の action に限られ、`user.*`・`permission.manage`・`privacy.*` を既に拒否している（`BreakGlassServiceImpl.validateAndSerializeActions` :316-331）。機能の開放は緊急の操作ではなく（閉じる方向は通常の管理者 1 名でできる）、break-glass の口座で開けると、IdP の障害の最中に監視の少ない口座で公開範囲を広げられる。incident の許可 action で `feature-enablement.*` を拒否し、session の判定でも拒否する（二重）。
- **bootstrap を不可にする理由**: bootstrap は初回の IdP・管理者の登録のための期限付きの local の session で、使える入口は `user`・`identity-provider` と `permission` の参照だけ（`BootstrapSessionFilter` :64・:73・:135-156）。bootstrap の最中は OIDC の管理者が揃っていない。本機能の入口を許可の一覧に足さない（bootstrap の filter が 403 にする）。
- 閉鎖も同じ session の規則とする（break-glass の口座で閉じる必要がある場面は、配備の設定の総スイッチで代える）。
- 行為者の値（`FeatureEnablementActor`）を作れるのは `FeatureEnablementActorPolicy.resolve`（この session の規則を通した値）だけで、controller 等が利用者 ID から直接作れない（構築子は package の中だけ。有効な管理者の DB の読直しも同じ package の service だけが呼ぶ。実装 review rb-fe-a1 P3-7）。service は受け取った行為者を要求ごとに DB から読み直す。

### 11.3 敏感な機能の追加の条件

NF07 保持・保全・DSAR を開く・閉じる操作と、NF07 の設定（変更と、値・理由の閲覧）は、privacy-admin に所属する有効な管理者に限る（`UserPermissionGroupMapper#selectEffectivePrivacyAdminUsernames` と同じ条件。`'*'`・`privacy.` の拒否行を持つ group にも所属する者は除く）。所属は要求ごとに DB から読み直し、照会できなければ拒否する。これは権限の規則で、二人目の確認ではない。REL・REG の要求ごとの既存の分離（解除の `error.privacy.holdReleaseSeparation`、有効化の `policyActivationSeparation`）は変えない。

### 11.4 監査

`method='FEAT_EN'`。application_code: `FEATURE_OPENED`・`FEATURE_OPENED_REASON`・`FEATURE_CLOSED`・`FEATURE_CLOSED_REASON`・`FEATURE_AUTO_CLOSED`・`FEATURE_MASTER_CLOSED`・`FEATURE_SETTING_CHANGED`・`FEATURE_SETTING_REASON`・`FEATURE_EVALUATION_UNVERIFIABLE`・`FEATURE_EVALUATION_RECOVERED`・`FEATURE_OPEN_CONDITION_EXPIRING`・`FEATURE_OPEN_CONDITION_LOST`・`FEATURE_OPEN_CONDITION_UNVERIFIABLE`・`FEATURE_SUBGATE_OPENED`・`FEATURE_SUBGATE_CLOSED`・管理者の role の付与の通知・NF05 の再起動の反映。理由の本文は 250 文字ごとの行に分ける（255 文字の列）。**NF07 は、理由の本文・設定の値・操作の指紋を監査に書かない**（「理由は履歴の行にある」の印だけ。監査の一覧と CSV は全ての管理者が読めるため）。署名・申請・組の code は**廃止**（古い行だけに残る）。

### 11.5 総スイッチ

§10。secret ではないため task definition の `environment` に置く。閉じる方向の操作のため ticket は要さないが、理由と期間を配備記録に残す。

## 12. 失敗の形と fail-closed

| 失敗 | 実効値 | DB の状態 |
|---|---|---|
| 起動時に snapshot を読めない | 全て閉（WARN） | 変えない |
| 読取りが `max-staleness` を超えて失敗 | 全て閉（`snapshot.stale`） | 変えない。読めれば戻る |
| 評価器の例外・照会の失敗（評価できない類） | その開放単位を `unverifiable_since` で全 instance で閉（書けなければこの instance の memory）。開く操作は 409 | 評価の間隔の 3 倍続けば `AUTO_CLOSED` |
| 条件の不成立 | 直ちに閉 | `AUTO_CLOSED`。書けなければ書込み待ち（書けるまで閉） |
| 評価器が無い | 開く操作は 409。開いていれば起動時の評価で閉 | `AUTO_CLOSED(evaluator.missing)` |
| 監査・履歴を書けない | 操作ごと rollback | 変えない |
| NF05 の起動の前に DB を読めない | NF05 は閉（`READ_FAILED`。履歴 `BOOT_READ_FAILED`） | 変えない |
| NF05 の truststore を読めない | その起動・その評価の間だけ閉 | 変えない（`BOOT_UNVERIFIABLE`・`unverifiable_since`） |
| 全ての process が古い接続の内容で動いている | どの process でも閉。WARN `FEATURE_JUDGED_ELSEWHERE` | 変えない（再起動で判定する） |
| PITR（backup からの復旧） | §13.1 の手順（最初の起動は総スイッチを閉） | 総スイッチの起動で `AUTO_CLOSED` |
| backup の書込み静止中 | 開く・閉じる・設定の変更は 503。自動閉鎖は書込み待ち | 静止の解除の後に書く |

## 13. 移行と過渡

- prod は新規構築で、以前の環境変数・署名・申請を移す処理は作らない。V204 は、V203 の開放状態の行を引き継がず、開いていた行があれば履歴に `AUTO_CLOSED`（`SCHEMA_V204`）を残す。V211 は、指紋の無い NF05 の行を閉じてから署名の表を消す。以前の V204 を適用した試しの DB は作り直す（comment の変更で checksum が変わった）。
- **local の Demo**: `dev` profile で `APP_FEATURE_ENABLEMENT_SOURCE=database` を付けて起動する。prod 専用の評価器を持つ開放単位は、dev では「評価器が無い」として開けない。

### 13.1 PITR（backup からの復旧）の後

開放状態・画面の設定・barrier の行が復旧の時点へ戻るため、次を必須にする（手順の正本は `restore-cutover.md` §4.7）: (1) 最初の起動は `FEATURE_ENABLEMENT_ALLOWED=false`。(2) 復旧の時点より後の `FEATURE_ENABLEMENT_EVENT`（CloudWatch Logs）を照合し、後で閉じた機能と変えた設定を洗い出す（log に設定の値は出ない）。(3) DB の上で全て閉じていて、書込み待ちの WARN が止まっていることを確かめてから `true` に戻し、設定を入れ直し、管理者が 1 件ずつ開き直す。CloudWatch Logs の保存期間は PITR で戻れる期間以上にする。

## 14. 管理者の継続性 guard との関係

- privacy-admin の人数は起動を止める条件ではなく、NF07 の開放の条件である。guard（`AdministratorContinuityGuard`）の privacy-admin の条件は、NF07 のどちらかが開いている（`OPEN`）時だけ判定する（`PrivacyEnablementStateReader`。状態を読めなければ全て拒否。WARN `errorCode=PRIVACY_ENABLEMENT_STATE_UNREADABLE`）。
- 判定の前に、開く操作が最初に取る世代の行を X lock する（どちらの順でも「開いているのに 2 名未満」にならない）。**lock した対象に管理者がいなければ、判定も世代の行の lock もしない**（3 つの条件はどれも管理者だけを数える。昇格・作成も人数を増やすだけ）。世代の行を待つと、所属の行を先に持つ退社の完了と循環待ちになるため。
- guard の入れ子（利用者の作成・更新から同じ利用者の権限 group の再割当）は外側の判定に任せる。外側と別の利用者を入れ子で変更する経路は無い（`AdministratorContinuityNestingGuardTest` が呼出しの関係を固定する）。
- OIDC の管理者・break-glass の人数の条件は機能の開放と関係しないため、変えない。

## 15. 画面と API

### 15.1 API（全て `ApiResult`。`/api/feature-enablement`。管理者だけ。全て行為者の判定を通る）

| API | 内容 |
|---|---|
| `GET /catalog` | 目録（key・親・設定・副入口・閉じる理由の区分） |
| `GET /units`・`GET /units/{key}` | 一覧（DB の状態・実効値と閉じている理由・最後の評価）・詳細（条件・設定・子・開いた時の記録。NF07 の理由と値は privacy-admin だけ） |
| `POST /units/{key}/evaluate` | 再評価（表示だけ。1 分に 1 回まで） |
| `POST /units/{key}/open-preview`・`POST /units/{key}/open` | 内容の確認・開く（§5.2・5.3） |
| `POST /units/{key}/close` | 閉じる（§5.5） |
| `GET /settings`・`POST /settings/{key}/preview`・`PUT /settings/{key}` | 設定の一覧・内容の確認・変更（§5.6） |
| `GET /events` | 履歴（対象の種類・開放単位・期間で絞る。`PageUtils.safePage`） |

申請・署名・組・延長の API は**廃止**（404）。

### 15.2 画面

`templates/feature-enablement/list.html` と `static/js/modules/feature-enablement.js`。tab は「機能」「履歴」「設定」。業務の言葉だけを 4 言語で出す（D-13）。手書きの dialog は SweetAlert2、文字は全て `esc()` を通す。履歴は、以前の種類の行を「以前の記録」と出し、以前の書き方の設定の行（`before=…;after=…`）も読む。

## 16. 試験の方針

- fast（H2）: 開く・閉じる・設定の変更・自動閉鎖・評価・snapshot・filter・画面の描画・文言の区分・旧い変数の拒否。試験用の評価器で条件を動かす（`FeatureEnablementTestConfiguration`）。
- MySQL（`@Tag("mysql")`）: `FeatureEnablementSchemaMySqlTest`（V203→V204→V211）・`FeatureEnablementConcurrencyMySqlTest`（並行）・`IntegrationHubEnablementRestartMySqlTest`（再起動）・`PrivacyAdministratorOpenRaceMySqlTest`・`PrivacyContinuityLockOrderMySqlTest`（guard との並行）・`FlywayProdFreshInstallMySqlTest`。
- 構造の守り: `FeatureEnablementCatalogCoverageTest`・`FeatureConditionGuideTest`・`PrivacyFeatureFlagReadGuardTest`・`IntegrationHubFlagReadGuardTest`・`ApprovalValueReadGuardTest`・`PrivacyFeatureEnablementDependencyTest`・`AdministratorContinuityNestingGuardTest`・`FeatureEnablementSchemaContractTest`・`DeployRunbookMigrationCountTest`。
- browser: `FeatureEnablementScreenBrowserTest`（実 Chrome。確認画面・接続の内容・履歴・設定・375px・console error 0）。
- node: `feature-enablement-setting-test.js`（設定の入力と表示、履歴の読取り、失敗の番号）。

## 17. 文書・運用の更新箇所

`feature-switches.md`（手順と条件）、`deploy-runbook.md`（§1.0 の 42、§1.2、§1.7、§3.3・§3.4、§4.4〜4.6、§5.5.1、§5.6、§8）、`restore-cutover.md` §4.7、`integration-hub-public-api.md` §14.1、`a1a-ingress-operations.md` §10、`production-bridge-phased-plan.md` §0、`pii-inventory.md`（DB-151〜159・FILE-011）、`infra/ecs/task-definition.prod.json` の注記・`infra/ecs/README.md`、`application-prod.yml` の comment。

## 18. 判断の記録

| 番号 | 判断 | 今の状態 |
|---|---|---|
| J-01 | 基盤の設定は配備に残す | 有効（D-7） |
| J-02・J-03 | NF05 は次の起動で開く、副入口は独立の単位にしない | 有効（D-2・D-10） |
| J-04〜J-08・J-14・J-15 | 二人の承認・申請の期限・署名の確認と上限・氏名の保存期間・D-06 の値 | **廃止**（D-12）。D-06 の値は画面の設定（FE-RQ-010） |
| J-05 | NF07 の行為者は privacy-admin | 有効（§11.3） |
| J-09 | 時間要因 | **廃止**（署名の期間が無い） |
| J-10 | 評価できない状態が間隔の 3 倍続けば自動閉鎖 | 有効 |
| J-11 | 総スイッチを戻しても自動では開かない | 有効（開き直すのは管理者 1 名） |
| J-12 | 旧い変数は値に依らず拒否 | 有効 |
| J-13 | 閲覧も管理者だけ | 有効 |
| J-16 | NF02 の暦は開放の時だけの条件 | 有効（D-9） |
| J-17 | guard は NF07 が開いている時だけ privacy-admin を判定 | 有効（§14） |
| J-18〜J-20 | 実装の細部 | git の履歴 |

## 19. 独立 review の指摘と対応箇所

以前の対応表（`96be3af4` ほか）は git の履歴にある。ENT-FE-C1〜C4 の review の指摘と対応は `tasks.md` の ENT の節。
