# Design — 派遣・準委任コンプライアンス台帳

> Test実行範囲は `test-execution-policy-s03-s17.md` のL0〜L5を正とし、通常Taskは定向・直接回帰、M taskで全量を行う。

## 1. DDL（S10正式V84）

> S10正式migration V84。V82は欠番として保持し、既存V83の後へ適用する。

- `m_workplace(id, customer_id, name, address, organization_unit, phone)`。
- `t_contract_compliance_profile(contract_id, contract_type_detail, workplace_id, work_description,
  work_time/break/holidays/overtime, command_person_contact_id, client/dispatch responsible person,
  responsibility_level/detail, workplace_limitation_date, organization_limitation_date,
  social_insurance_procedure_incomplete_reason, health/pension/employment status/reason/expected_date,
  dispatch_fee_amount/basis/currency, benefits_detail, dispatch_headcount,
  agreement_target_flag, indefinite_worker_flag, age_over_60_flag, worker_restriction_type,
  source/client complaint contacts, treatment_scheme, training/safety/insurance fields,
  instruction_route, subcontract_allowed, acceptance_method, version)`。
- `t_contract_compliance_snapshot(contract_id, snapshot_version, snapshot_hash, typed fields, typed snapshot)` と
  `t_contract_compliance_worker_snapshot(contract_id, worker_id, snapshot_version, snapshot_hash, typed fields)`。
- `t_compliance_finding(id, contract_id, code, severity, status, detected_at, due_date,
  acknowledged_by/at, resolution_note, evidence_document_id)`。苦情・教育・雇用安定・紹介予定・月次実績は専用history tableで反復保存する。
- `t_document_delivery(document_id, recipient_contact_id, template_version, effective period, snapshot_hash,
  recipient_display_snapshot_hash, company_config_snapshot_hash, delivery_business_key, generation_state, delivery_method, delivered_at, confirmed_at)`。新規rowはbusiness key UNIQUE、
  `CREATING -> READY`を同一transactionで確定し、client idempotency keyとは別に業務重複を防止する。

> **R5補正**: 上記は実装前の短縮表であり、現行V84実装の合格を意味しない。公式mappingとの1対1対応、履歴table、明示NULL、legacy/partial/repair経路は§5.5/§6.2を正本とする。未決の法的意味をTEXT/JSONへ圧縮してDDLを確定してはならない。

## 2. Rule engine

- 既存`LaborComplianceService`を`ComplianceRule`群へ分解するが、4既存code/挙動を維持。
- Rule inputはcontract/profile/BP tier/attendance/acceptance/document delivery。
- findingsは同じ`contract+code+condition fingerprint`でupsertし、解消時にstatus更新。毎回重複insertしない。
- 法的適用判定ではなく`MISSING_*`, `DEADLINE_*`, `RISK_*`を返す。

## 3. 帳票

- `ComplianceDocumentGenerator`と帳票種別別template version。
- 公式様式の項目対応表を`field-mapping.md`としてURL/版/確認日/effective period付きで保存する。
- mapping lifecycleは`DRAFT -> PROVISIONAL_REVIEWED -> ACTIVE -> SUPERSEDED`。L0と独立Reviewで
  `PROVISIONAL_REVIEWED`となり開発baselineにできる。runtimeの`COMPLIANCE_RESPONSIBLE` assignment、
  対象version/hash及びreview policy hashへの実actor承認event、ページ設定された動的policyを満たす実在external Reviewが
  揃うまで`ACTIVE`化と本番交付を禁止する。reviewer typeの具体値をcode/DDL/seedへ固定しない。
- `COMPLIANCE_RESPONSIBLE`は管理者がworkplace単位・半開区間`[effective_from,effective_to)`で指名・交代する。
  対象workplaceはcontract requestではなく`t_contract_compliance_profile.workplace_id`からserver-side解決する。
  特定の自然人をcode/spec/seedへ固定せず、
  承認eventにactor ID、表示名snapshot、role、日時、mapping version/hash、根拠資料を保存する。
- PDF/Excelどちらを採用するか帳票別に決め、生成物はarchive登録。

### 3.1 T064実装時の逸脱・範囲（R15指摘対応・決定済み）

- **archive正本は常にFULLで生成し、downloadはviewer roleで再maskする**（R4.2）。
  冪等キー`(contract_id, document_type, template_version, snapshot_hash)`はrole非依存で全roleが共有する。
  マネージャーはMASK済みPDF、営業はLIMITED済みPDFのみ取得できる。配信物は再レンダリングであり、
  archive正本（FULL）とはバイト列が異なる。scanStatus CLEANの正本登録がdownloadの前提gate。
- **営業の帳票API**（R4.1/R4.2の「同左」を適用）: 一覧とmasked（LIMITED）downloadは可。
  生成・受領確認はwriteであり、営業は403（fail-closed。決定表にwrite列が無い中の安全側判断）。
- **帳票の出力項目scope**: generatorはsnapshot typed列に存在する項目を出力する（MAPPING-2026-07）。
  履歴table・worker snapshot由来の項目（苦情処理状況・キャリアconsulting・教育訓練・紹介予定・
  紛争防止・差異通知・性別/年齢/雇用期間・無期/60歳区分など）は、それらの行を作成する実装が
  存在しないためT064では出力せず、**T066（M）で履歴連携と共に全項目化**する。
  template versionは生成時に`m_system_config`の`compliance.template.<TYPE>.version`から解決し、render_input_hashへ含める。帳票へ実際に渡すcompany name/address/representativeとrecipient/display値も
  canonical snapshot hashへ含める。現在masterの更新時刻だけではbusiness keyを変えないが、実際のrender contentが変わればsnapshot hashとbusiness keyを変える。
  download時にconfigを再読せず、PDF renditionだけを正本とする。
  - **T066 Mでの最終化（R18）**: worker snapshot由来項目（性別・年齢区分・雇用期間種別/期間・
    無期雇用flag・60歳以上flag・労働者制限種別）は、`t_contract_compliance_worker_snapshot`が
    存在する場合に派遣元管理台帳へ出力する（`ComplianceDocumentGenerator`のworker引数。
    worker snapshotは帳票の交付日時点以前で最も新しい確定版だけを選び、交付後の版や
    `snapshot_at`不明の版は出力しない。worker snapshot未作成時はworker項目だけを省略し、帳票生成は継続する）。**履歴table由来項目（苦情処理状況・キャリアconsulting・
    教育訓練・紹介予定・紛争防止・差異通知）は、当該履歴を作成する書き込み経路が本specの実装範囲に
    存在しないため、`GATE-T066-HISTORY`を**TRACKED P2 / production release gate**へ分離する**（既存の反復履歴tableはT061で
    整備済み。書き込み経路は別spec/将来実装）。未実装を受入済みとは扱わず、対象fieldを必要とするproduction帳票は
    後続history spec完了まで交付禁止とする。一方、S10 spec PASSとS12開始は阻害しない。
- **当事者（派遣元=自社）** は`company.name`/`company.address`/`company.representative`
  （m_system_config）をsnapshot化して出力する。自社マスタが未実装のためconfigを正とする。

### 3.2 T065実装時の逸脱・決定（R3.3/R3.4）

- **期限通知の源**: 抵触日・文書期限の90/60/30日前通知は`t_compliance_finding.due_date`を正とする
  （ruleが算定した抵触日等）。帳票特有の期限はT066で`DEADLINE_*`系findingへ拡張する。
- **通知宛先は個人指定**（design §5.3）: 担当営業（契約sales_user_id）とHRユーザー（role=HR・有効）
  の各ユーザーへ`publishToUser`で発行する。組織一斉通知はしない。
  通知のdedupeKeyは`COMPLIANCE_DEADLINE:{findingId}:{段階}:user:{userId}`（宛先込みで1回）。
- **段階**: 90/60/30日前の各段階は初回該当時に1回だけ通知（同日・同段階の再実行で増えない）。
  91日=通知なし、90日ちょうど=90日前段階、89日=追加なし（60日前段階は60日ちょうどに発火）。
- **例外承認の失効**: EXCEPTION_APPROVEDには`t_compliance_finding.exception_expires_at`
  （V85で追加、V1は定義しない=MigrationScriptIntegrityTest規則）を保存し、
  期限超過を日次scheduler（ShedLock）でOPENへ戻す。
- **finding対応操作**: ack（OPEN/IN_PROGRESS→ACKNOWLEDGED）、in-progress、resolve（根拠note必須、
  任意evidence_document_id）、exception（note＋未来expiresAt必須）をAPI化。管理者/HR/マネージャーのみ
  （営業403）。遷移は@Version CASでrule実行との競合を制御。

## 4. UI

- contract detailにcompliance profile/findings/documents。
- `/compliance`は現行リスク一覧を拡張し、期限/状態/担当/filterを追加。
- sensitive fieldはpermission mask。

## 5. 決定表

既定解は `customer-product-expansion-2026/platform-invariants.md`。ここには本spec固有の行と逸脱だけを書く。

### 5.1 時間・asOf

法定帳票は「契約時点の条件で再生成できる」ことが要件（R1.4 / R5）。snapshot設計が本specの中核である。

| 対象 | current | history | snapshot | asOfで読む源 | 明示NULLの意味 |
|---|---|---|---|---|---|
| 就業条件 | `t_contract_compliance_profile`現在値 | `t_contract_compliance_snapshot` append-only | snapshot rowのtyped列＋`typed snapshot` | **帳票の交付日時点のsnapshot** | 未入力＝`MISSING_*` finding対象 |
| 就業先 | `m_workplace`現在値 | — | profile snapshotへ名称/住所を含める | 契約時点のsnapshot | 未設定＝finding |
| 指揮命令者 | `command_person_contact_id` | contact側の期間 | snapshotへ氏名を含める | 契約時点 | **未設定＝派遣ではfinding、準委任では正常** |
| 抵触日 | `workplace_limitation_date`＋`organization_limitation_date` | snapshot rowへ算定結果を保存 | 2種のdateを別々にasOf解決 | 現在値または交付snapshot | **未算定**。「抵触日なし」ではない。算定不能をfindingにする |
| 保険/教育訓練 | profile各field | — | snapshot | 契約時点 | **未確認**（「不要」ではない） |
| finding | `t_compliance_finding.status` | `detected_at`＋解消履歴 | — | 現在値 | — |
| 帳票交付 | `t_document_delivery` | 交付ごとに行追加 | — | 交付日 | `confirmed_at IS NULL`＝**受領未確認**（未交付ではない） |

- `workplace_limitation_date` または `organization_limitation_date` がNULLを「抵触日なし＝安全」と扱わない。
  **算定できていない**状態であり、それぞれ `MISSING_WORKPLACE_LIMITATION_DATE` / `MISSING_ORGANIZATION_LIMITATION_DATE`
  findingを出す。S02の「履歴なしとNULLの混同」と同型の事故になる。旧単一`limitation_date`はF1契約から除外する。
- 抵触日の算定は**後続契約・組織単位変更を考慮**する（R3.3）。契約単体で算定しない。
  同一要員×同一組織単位の契約chainを辿る。

### 5.2 期間代数（抵触日・契約chain）

| case | 期待 |
|---|---|
| 契約の連続更新 | chainを辿って通算。更新のたびに0からリセットしない |
| 空白期間あり（クーリング） | 前の派遣の終了日の翌日＋3か月より後に次が始まるときだけ数え直す（#1025。例: 終了2027-03-31→再開2027-07-01は続き、07-02は数え直し） |
| 組織単位の変更 | 変更後は別カウント。ただし変更の実体が同一かをfindingで人へ確認させる |
| 同日開始の新契約 | 前契約を前日で閉じてchainを繋ぐ |
| 未来開始の契約 | 現在の抵触日算定に含める（先読み警告） |
| 複数契約が同時並行 | それぞれ独立にカウントし、最も早い抵触日を採る |

上限は個人単位・事業所単位とも既定36か月、クーリングは既定3か月で、どちらもconfig値
（`compliance.limitation.*-months` / `compliance.cooling-period-months`）とし、コードへ直書きしない。
個人単位は同じ要員×同じ就業事業所×同じ組織単位（`workplace_unit_id`、未登録の古い契約だけ
同じ事業所内で名前比較）。事業所単位は派遣先の通知（`t_workplace_limitation_notice`）の最新が正で、
無ければ全要員の派遣からの参考値とし、本番帳票には使わない。数えるのは派遣契約だけで、
準委任・開始前解約は除き、解約は実終了日まで、準備中は警告のため数える。
対象外（無期・60歳以上は雇用条件・生年月日から自動、他は根拠必須）には未算定findingを出さない。
手入力が計算より遅い場合は `LIMITATION_DATE_MISMATCH` findingを出す（#1025）。

対象外の判定日は今日（派遣期間の外なら端の日）で、画面・finding・帳票が同じ判定を使う（#1518）。
派遣の途中で無期・60歳以上になった人は、その日から対象外になり、対象外が始まった日を持つ。
初期値は、無期は雇用条件の適用開始日、60歳以上は60歳の誕生日（社労士・労働局への確認待ち）。
45歳以上・18歳未満の区分は派遣開始日のまま変えない。

事業所単位の参考値は、対象外の人（根拠のある手入力の対象外を含む）の派遣を数えない。途中で対象外に
なった人は、対象外になる前日まで数える。本人が対象外でも、同じ事業所の有期の人の抵触日は消えない。

派遣先通知書を交付した後に無期・有期の別か60歳以上の別が変わると、`CLIENT_NOTICE_CHANGE_REQUIRED`
findingを1件出す。最後に交付した通知書のworker snapshotと今の内容を比べ、通知書を作り直して交付すると
解消する。確定済みの帳票とsnapshotは書き換えない。

### 5.3 主体 × 操作 × 可見母集団

**R4.1の権限が本specの主要リスク。** 個人別台帳と待遇情報はHR/法務/管理者限定であり、
営業は契約に必要な限定項目だけを見る。この差は**field単位**であって画面単位ではない。

| 主体 | list/detail/count | export/download | notification | scheduler/async |
|---|---|---|---|---|
| 管理者 | 全件・全field | 全件・全field | 全finding | deadline batch |
| 法務/HR | 全件・全field（待遇・個人情報含む） | 同左 | 担当findingと期限 | — |
| マネージャー | 組織scope ∩ DataScope。**待遇・個人情報field はmask** | 同左（maskしたまま） | 自組織のfinding | — |
| 営業 | 既存DataScope（担当契約）。**契約に必要な限定fieldのみ** | 同左 | 自担当契約のfinding | — |
| 要員 | 自分の就業条件明示書のみ（S14経由） | 同左 | — | — |
| portal user | 不可視 | — | — | — |
| scheduler principal | 全件 | 帳票生成のみ | 宛先は担当営業/法務/HR | 90/60/30日前通知 |

- **exportとPDFに同じfield permissionを適用する**（R4.2）。
  画面でmaskした待遇情報がCSV/PDFで素通しになる事故を防ぐ。§2.3のconsumer inventory必須。
- 既存`LaborComplianceService`の`/api/compliance`は管理者/マネージャー限定である。
  本specでfindingを他画面（契約detail等）へ埋め込む場合、
  `MonthlyClosingServiceImpl.canViewCompliance()`と同じ方式で**menu権限を再チェック**する。
  画面自身のmenu権限で足りるとみなさない。

### 5.4 状態機械と競合

| 状態 | 許可遷移 | 防重手段 | competing writer | rollback |
|---|---|---|---|---|
| mapping DRAFT | →PROVISIONAL_REVIEWED | 公式source/版/effective period＋L0＋独立Review、mapping hash固定 | mapping編集 | DRAFTの新versionを作成 |
| mapping PROVISIONAL_REVIEWED | →ACTIVE / →SUPERSEDED | runtime role assignment＋対象hash承認event＋freeze済み動的Review、ACTIVEはinclusive effective period内。current ACTIVEの無期限期間とはfuture candidate 1件だけschedule共存可。future_slot UNIQUEで競合を直列化。future_slotは登録時ではなく、審査を終えた→ACTIVE操作の時に取る（未審査の版が枠を占めて登録し直せなくなるのを防ぐ）。昇格（promote）は→ACTIVEと同じ確認を再度行う。current ACTIVEより開始日が早い版は予約させず、予約は取り消せる（future_slot=NULL、statusは不変） | 承認とmapping改定 | future/expired、承認対象hash不一致、invalid deployment timezone、future_slot競合なら遷移拒否。成功transitionだけfuture_slot=NULLを同一CAS transactionで行い、時刻経過・失敗・rollbackでは1を維持。未使用PROVISIONALのSUPERSEDEDはreasonのみでgate hash NULL |
| mapping ACTIVE | →SUPERSEDED | 新versionの有効化CAS、または明示終了 | 法令・様式更新 | 置換時だけ旧SUPERSEDED eventへgate snapshot hashを保存し、過去帳票snapshotを保持 |
| mapping ACTIVE | ACTIVEのまま（内部承認の追記） | idempotency keyに就業場所と担当割当を含める（同じ担当割当での重複は409、指名し直した後は再承認できる） | 有効化後に増えた就業場所の承認 | 承認eventは追記のみで、mappingの状態とhashは変えない。DRAFT・SUPERSEDEDへの承認は拒否する |
| profile 未入力 | →入力済 | 状態CAS | — | — |
| 入力済 | →確定（帳票生成可） | version CAS | 同時編集 | 入力済へ |
| 確定 | →改定（新version） | current pointerのexpected-version CAS | pointerをロックしてversion予約→snapshot INSERT→pointer切替 | CAS/一意/FK失敗は全rollback、A/B/Aの履歴を保持 |
| snapshot history | ←改定/訂正 | UNIQUE(contract_id,snapshot_version)、content hashは索引のみ | operation retryと新operationを区別 | 通常UPDATE/DELETE禁止。承認済みretention purge以外は削除不可 |
| finding OPEN | →acknowledged / →解消 / →例外承認 | 状態CAS | rule再実行との競合 | OPENへ戻る（再検出） |
| acknowledged | →対応中→解消 / →例外承認 | 状態CAS | — | — |
| 解消 | 再検出でOPENへ戻りうる | fingerprint一致で同一findingを再利用 | — | — |
| 例外承認 | 承認期限まで抑止 | 期限切れでOPENへ | — | — |

- findingは(contract_id, code, condition_fingerprint)でupsertし、既存4ruleのcode/挙動を維持する。
- content hashは履歴の同一性を示すがretryの冪等性キーではない。A(v1,hA)→B(v2,hB)→A(v3,hA)を許可する。
- V102適用前の帳票生成冪等キーは(contract_id, document_type, template_version, snapshot_hash)である。
  G2 follow-up後はmapping version/hash、review policy hash、gate snapshot hash、render input/rendition groupを追加し、snapshot保存の
  operation idempotencyとは別契約にする。state-changing G2 operationは`t_compliance_operation_ledger`で再送結果を固定する。

### 5.5 F1 schema / history matrix（R5で確定する技術契約）

| 領域 | current row | append-only history / snapshot | NULL・競合規則 | 担当task |
|---|---|---|---|---|
| 公式mappingのtyped field | t_contract_compliance_profileの専用列（2種制限日、SRC-E⑱、料金、責任、福利厚生、人数、協定/無期/60歳） | t_contract_compliance_snapshotへ同じ列名で複写 | 96 stable IDは専用列または指定historyへ1対1。未確認はNULL＋finding | T061 |
| workplace/organization | current master reference | t_contract_compliance_snapshotのtyped workplace/organization列 | master更新は過去snapshotを変更しない | T061 |
| worker-specific | current profileはcontract単位 | t_contract_compliance_worker_snapshot＋t_contract_compliance_worker_state | UNIQUE(contract_id,worker_id,snapshot_version)、worker current pointer/CASはworker別 | T061 |
| 苦情・雇用安定・教育・career・紹介予定 | currentは条件/窓口のみ | 各history tableを反復行として保存 | event訂正は新event INSERT、旧event不変 | T061/T062/B1 |
| profile snapshot | current profile＋current_snapshot_id/current_snapshot_version | t_contract_compliance_snapshot、UNIQUE(contract_id,snapshot_version)、content hashは非一意索引 | operation idempotencyはoperation_idで分離。A/B/Aを3version保持 | T061/B1 |
| snapshot operation | current pointerには含めない | t_compliance_snapshot_operation（operation_id、expected version、resulting snapshot、request hash、status） | 同じoperation retryは1行、新operationは同じcontentでも新version | T061 |
| G2 operation | current rowには含めない | t_compliance_operation_ledger（tenant/type/key/request hash/state/result reference/result summary/failure/lease） | lease中の同key再送は409、完了後は保存resultを200で返す。同key異payloadは409、永久保持 | T061/T066 |
| delivery rendition | current masterには依存しない | delivery_business_key UNIQUE＋既存profile snapshot、optional worker snapshot ID/hash、resolved workplace ID、recipient_display_snapshot_hash、company_config_snapshot_hash＋FULL/MASK/LIMITEDのimmutable `t_document_version`、deliveryのrender_input_hash | client keyとbusiness keyを分離。business keyはstable snapshot/実render content/証跡/版から作り、gate/render評価時刻とasOfを含めない。worker snapshot不在はpair NULL＋worker項目省略で生成継続。workplace/config snapshot tableは作らず、PDF renditionをcontent正本とする。3 renditionのいずれか失敗は全rollback。legacy NULL rowは既存ACL/CLEANでdownload可、新規rowはREADYだけdownload可 | T064/T066 |
| reviewer credential | reviewer masterには原文を戻さない | credential crypto envelope＋key version＋masked snapshot | 専用AES-256-GCM、INSERT前operation_id AAD、optional未入力4項目NULL、旧key read/current key write、復号失敗はgate fail-closed | T066 |
| explicit NULL | mutable current nullable columns only | history/snapshotは不変 | FieldStrategy.ALWAYS＋full DTO。省略PATCHはreject、CAS失敗はrollback | T061/T062 |
| history correction | current clear inventoryには含めない | event_id/event_type/supersedes_event_id/correction_reason/actor/occurred_at/effective interval/asOf key | 旧行UPDATE/DELETE禁止、CORRECTED/CANCELLEDは新行 | T061/T064 |
| retention purge | 通常mapperには削除操作なし | legal hold対象は保持 | 承認済みpurge operation id＋権限分離procedure＋監査eventのみ | T066/B1 |
| permission boundary | internal entity/tableを直接portal/AIへ渡さない | current/historyを同一tenant/data/org/file scopeで読む | detail/list/countはT063、CSV/Excel/PDF/downloadはT064 | T061/T063/T064 |
| migration path | fresh V1→V84 | exact V83 legacy、partial、failed history/repair | existing契約no-backfill、post-applyはforward repair | T061 |

このmatrixはlegal semanticsを新規確定しない。COMPLIANCE_RESPONSIBLEはruntime承認roleのassignment/監査だけを扱い、料金意味・2種制限日の法的表示条件・条件付き項目の適法性はGATE-T066-FIELD-SEMANTICSへ分離する。保存形状・NULL意味・競合境界はこのmatrixで確定済みである。

### 5.6 Snapshot write protocol / immutability enforcement

1. contractまたはworkerのcurrent stateをSELECT ... FOR UPDATEし、operationのexpected current versionを検証する。
2. t_compliance_snapshot_operationへoperation idempotencyを記録する。同じ成功operationのretryはresulting snapshotを返し、再INSERTしない。
3. next snapshot versionを予約し、typed snapshotをINSERTする。content hashの重複は許容する。
4. current pointerをexpected-version CASで切り替える。CAS/FK/一意制約失敗はoperation、snapshot、pointerを全rollbackし、orphan 0にする。
5. snapshot/history tableはDB triggerまたは権限境界でUPDATE/DELETEを拒否する。application mapperはINSERT/SELECTのみを公開する。
6. legal hold確認済みのretention purgeだけは承認済みpurge operation id、権限分離procedure、監査eventを伴う明示経路とする。通常endpointから呼べない。
7. history訂正はevent_type=CORRECTED/CANCELLED、supersedes_event_id、correction_reasonを持つ新行INSERTで行い、asOf解決は最新の有効eventを読む。
8. mapping sourceはDRAFT parent中だけ通常編集を許可し、freeze後はDB triggerでINSERT/UPDATE/DELETEを拒否する。source triggerの欠落・partial適用は
   V102 direct regressionでfail-closedとする。
9. G2 operationのresponse retryは`t_compliance_operation_ledger`のresult referenceからallow-list DTOを再構成し、raw response/PIIを保存しない。

## 6. テスト

rule境界、finding upsert/解消、帳票field mapping、deadline scheduler、profile snapshot、PII permission、
既存4rule回帰、法務fixture golden file。

T060 L0は、全mapping行の公式URL/版/確認日/effective period、mapping hash、`DRAFT -> PROVISIONAL_REVIEWED`条件、
特定自然人の事前固定がないことを検証する。実actor承認eventがないことは開発baselineの失敗条件にしない。
Mでは、runtime assignment/承認event/freeze済み動的Review policyを満たす実在外部Reviewのいずれかが欠ける場合に`ACTIVE`化と本番交付が拒否され、
対象hash不一致の承認eventが無効であることを検証する。

### 6.1 G2 gate test matrix

以下の既存IDはG2 gateのbaseline回帰IDとして維持する。R19-P1-01実装では§7及び
`g2-gate-decision-delta-r19-p1-01.md` §13のtraceable matrixへ展開し、固定専門家typeを前提にしない。R21 fixでは
`G2-IDP-01..15`、`G2-LIFE-01..11`、`G2-DEL-12..17`、`G2-SEC-12..18`、`G2-MIG-10..12`を追加する。

| test ID | level / task | setup | operation | expected |
|---|---|---|---|---|
| G2-GATE-L0-01 | L0 / T060 | 公式source/版/確認日/effective periodと全fieldを持つDRAFT。runtime assignmentなし | L0と独立Review | `PROVISIONAL_REVIEWED`。T061〜T065の開発開始可 |
| G2-GATE-L0-02 | L0 / T060 | G2正本、spec、mapping、seed data | 特定の氏名/user ID固定をscan | 固定0件。role codeとruntime指名規則のみ |
| G2-GATE-L2-01 | L2 / T061-T064 | PROVISIONAL_REVIEWED、active assignmentなし | ACTIVE化または本番交付 | fail-closed。状態不変、監査event |
| G2-GATE-L2-02 | L2 / T061-T064 | active assignmentあり、承認eventのmapping hashが不一致 | ACTIVE化 | 拒否。対象version/hash一致を要求 |
| G2-GATE-L2-03 | L2 / T061-T064 | 旧責任者の承認後に管理者が交代 | assignment終了/追加 | 旧承認actor snapshotと過去帳票は不変 |
| G2-GATE-M-01 | L4 / T066 | assignment/承認eventあり、freeze済み動的Review policyを満たす実在外部Reviewなし | M PASSまたは本番交付 | 拒否。PROVISIONAL_REVIEWEDを維持 |
| G2-GATE-M-02 | L4 / T066 | active assignment、対象hash承認event、freeze済み動的Review policyを満たす実在外部Reviewが有効 | ACTIVE化と本番交付 | 成功。version/hashと全証跡を監査保存 |

### 6.2 T061 F1 direct regression matrix（R5 fix scope）

| test ID | level | fixture / operation | expected |
|---|---|---|---|
| F1-MAP-01 | L1 | FM-C-01〜FM-L-30の96 stable row IDをcanonical schema manifestへ照合 | 全96 IDが専用typed columnまたは指定historyへ1件ずつ解決。technical shape未解決0件 |
| F1-SNAPSHOT-01 | L2 | 同じoperation retry、A(v1,hA)→B(v2,hB)→A(v3,hA)、direct SQL UPDATE/DELETE、失敗rollback | 同じoperationは1行、A/B/Aは3version、同じcontent hashを許容、pointerはv3、旧snapshot不変、orphan 0、直接変更拒否 |
| F1-SNAPSHOT-02 | L2 | worker A/Bを独立に同時改定し、expected current versionを競合させる | workerごとにcurrent pointer/version/CASが独立し、各競合は1勝、FK/rollback後orphan 0 |
| F1-NULL-01 | L2 | field-mapping §4.3のcurrent clearable field familyを値→明示NULL、field省略PATCH、CAS失敗 | current列だけNULL化、旧値残存なし、CAS失敗は全rollback。T061ではraw SQL＋MyBatis-Plus full DTOのmapper test（F1NullClearMapperTest）で値→NULLとCAS 0行を担保し、省略PATCH rejectはT063のAPI導入時にvalidationとして担保する |
| F1-HISTORY-CORRECTION-01 | L2 | complaint/direct-hire/notification differenceの原event→CORRECTED/CANCELLED event | 旧eventは不変、新eventにsupersedes/correction reason/actorを保存、asOfは最新有効eventを解決 |
| F1-MYSQL-FRESH-01 | L1 | 空DBをV1→V84 | V1 baselineとV84が同じtable/FK/index/entity契約を形成し、skip 0 |
| F1-MYSQL-LEGACY-01 | L2 | exact provenance付きV83公開形状＋既存契約fixtureへV84適用 | V83 fixture、既存契約、success/checksumを固定し、推測backfill 0、未確認はfail-closed |
| F1-MYSQL-PARTIAL-SCHEMA-01 | L2 | table/column/index/FKのpresent/absent/old definitionを持つpartial fixtureでV84/retry | 各差分を検出して再開し、freshと同じschemaへ収束 |
| F1-MYSQL-FAILED-HISTORY-REPAIR-01 | L2 | failed history row、checksum不一致、repair→forward migration | repair前は起動/交付fail-closed、repair/checksum/installed_onをassert、V84は一度だけ完了 |
| F1-MYSQL-POST-APPLY-ROLLBACK-01 | L2 | 適用前commit revertと適用後commit revertを別実行 | 適用前revertは安全、適用後revertはDB rollback扱いせずforward repairのみ許可 |
| F1-PII-OWNERSHIP-01 | L1 | T061 entityのportal/AI consumer scan | 直接公開0件。detail/list/countはT063、CSV/Excel/PDF/downloadはT064のmatrixで証明 |

### 6.3 T066 M direct regression matrix

| test ID | level | fixture / operation | expected |
|---|---|---|---|
| T066-ASOF-01 | L2 | H2実APIでworker snapshotを交付日時点の前・同時刻・後・`snapshot_at` NULL・未作成で用意し、生成archive・FULL download・MASK/LIMITED download・template version切替・再生成を実行 | 生成時に一度だけ確定した`deliveredAt`をdeliveryへ保存し、archiveとdownloadが同じ交付時点の最新確定版だけを使う。交付後/asOf不明のworker項目は出力せず、snapshot未作成時はworker項目なしで生成を継続し、ID/hashは同時NULL、partial NULLを拒否する。mask・template切替・stable business keyによる時刻を跨ぐ異key再生成・legacy NULL downloadを維持する |

## 7. R19-P1-01 G2 gate decision delta（R10受理済み現行正本）

`g2-gate-decision-delta-r19-p1-01.md`を本sectionの詳細決定表とする。R10はHead `3f7cc518`で
`ACCEPTED_FOR_IMPLEMENTATION`を記録済みである。実装は許可されたが、実在証跡・browser受入・T066 L4・R10最終Reviewまでは
ACTIVE化、本番交付、T066完了、S10 PASSを許可しない。

### 7.1 確定した設計境界

- tenant-level mapping ACTIVEとworkplace-level delivery approvalを分離する。ACTIVE化で指定するapproval eventは
  tenant mappingの有効化根拠であって他workplaceの交付権限ではない。
- 9 domain table（mapping version/source、dynamic reviewer type、requirement group/type、workplace assignment、
  approval/external review/status event）に`t_compliance_operation_ledger`を加えたV102候補とし、source freezeは
  parent statusに応じたINSERT/UPDATE/DELETE、event 3表はUPDATE/DELETEをMySQL triggerでも拒否する。
- reviewer policyはgroup間AND、group内type OR、minimum distinct reviewerで評価する。typeは完全動的、policyはmapping versionへfreezeする。
- `mapping_hash`、`review_policy_hash`、`gate_snapshot_hash`、`render_input_hash`、operation request hashを別canonical payloadとして計算する。
- delivery時に既存profile snapshot、optional worker snapshot ID/hash、resolved workplace ID、render_input_hashとFULL/MASK/LIMITEDのimmutable document versionを保存し、
  `delivery_business_key`を生成済みrendition_group_idから独立してUNIQUE化する。新しいworkplace/config snapshot tableは作らず、downloadはcurrent masterをrender入力にしない。PDF renditionをcontent正本とする。
- credential snapshotは専用AES-GCM/key version/rotation契約で保存し、prod key欠落・改竄・復号失敗はfail-closedとする。
- credential keyは`ComplianceGateCredentialKeyProvider`がdeployment secret storeから解決し、MFA/Freee/BP鍵や別providerへfallbackしない。
- internal/external event reducer、ACTIVE 21-step transaction、formal generate/preview、過去delivery download、
  `/compliance-gate` action permission/capability/evidence DTOを同decision delta §§5〜10で固定する。
- 現行独立DBではdeployment tenantを`app.security.oidc.tenant-id`からserver-side取得し、request tenantを信用しない。
  A/B testは防御的SQL境界であり、共有DB production対応完了を意味しない。

### 7.2 migrationと受入

- common V99は永久欠番、V100は`migration-dev`実在、common V101は既存用途を維持する。
- S10 G2 follow-upはV102、S12〜S17はV103〜V108。V84/V85/V101を変更しない。
- direct regressionはdecision delta §13の`G2-ASG/POL/EVT/ACT/DEL/SEC/MIG`全caseをrequirements R6〜R10へtraceする。
- browserはPhase A previewとPhase B formal deliveryへ分ける。Phase Bは実在assignment actor、実在external reviewer、
  freeze済みpolicy、実在CLEAN evidenceを必要とする。
- `GATE-T066-HISTORY`はtracked P2 / production release gateであり、S10 PASS/S12開始のblockerではない。
  G2 mechanism、実在証跡、browser目視、R10最終Reviewは引き続きT066/S10 PASS条件である。

### 7.3 R22 schema implementation contract

- assignmentの`effective_from/effective_to`はMySQL `DATETIME(6)`、Java `LocalDateTime`、H2 `TIMESTAMP(6)`で統一する。
  半開区間は`from <= asOf AND (to IS NULL OR asOf < to)`、隣接だけ許可する。
- open assignmentは`effective_to IS NULL AND active_slot=1 AND ended_by IS NULL AND end_reason IS NULL`、
  finite assignmentは`effective_to IS NOT NULL AND active_slot IS NULL AND ended_by/end_reason IS NOT NULL`とする。
  mappingもACTIVEだけslot=1、それ以外NULLであり、NULL-safe CHECK/triggerをMySQL/H2へ同期する。
- G2 childのmapping/group/type/assignment/workplace/document/version/snapshot参照は、parentの`UNIQUE(tenant_id,id)`を参照する
  `(tenant_id,parent_id)`複合FKとする。approval/external eventの`target_event_id/supersedes_event_id`も同tenant self複合FKとし、
  `sys_user`だけはG0現行DBにtenant列がないためscalar FK＋service tenant境界を維持する。
- V102 retryは`information_schema`でtable column shape、column type/length/NULL/default/precision、indexの列順/列数/UNIQUE属性、
  named UNIQUE/CHECK/FK、triggerをcanonical manifestと照合する。全named UNIQUEは列数・列順・`NON_UNIQUE=0`まで検証し、
  named CHECKはcanonical expressionへdrop/re-addして旧定義を収束させる。欠落indexは追加し、同名indexの誤定義、欠落constraint、
  不一致columnは`G2_V102_INDEX_SHAPE_MISMATCH`、`G2_V102_CONSTRAINT_SHAPE_MISMATCH`、
  `G2_V102_COLUMN_CONTRACT_MISMATCH`でfail-closedし、承認済みforward repairを要求する。旧FK/triggerはnamed drop/re-addする。
  V102適用後のgit revertはDB rollbackではなく、Flyway history/checksum確認後のforward repair migration/runbookで扱う。
- event mapperは明示INSERT/SELECT APIのみ、operation ledgerはclaim/selectとPROCESSINGからのexpected-version CAS、
  retryable FAILEDからPROCESSINGへ戻すexpected-version CASのみを公開する。claim INSERTはmapperが
  `state=PROCESSING`、`retryable_flag=0`、`attempt_count=1`、`version=0`、`deleted_flag=0`を固定し、
  `finished_at`・`failure_code`・result/reference全列をNULLで開始する。MySQLのBEFORE INSERT triggerも同じ初期値を
  再検証する。operation resultは、`SUCCEEDED`だけが`finished_at`非NULL、`failure_code` NULL、
  `result_summary_canonical`・`result_http_status`・`result_hash`全て非NULLで保持する。`PROCESSING`は
  `finished_at`・`failure_code`・result/reference全列をNULL、`FAILED`は`finished_at`・`failure_code`を非NULLかつ
  result/reference全列をNULLとする。`completeFailureCas`はpayloadを受け取らず、DB CHECK/triggerと同じ状態行列を適用する。
  `completeFailureCas`はretryable flagを保存し、
  `restartFailedCas`はretryable=1だけを再開する。operation ledger entityは`BaseEntity`を継承せず、DB triggerでDELETE、
  identity/result改変、PROCESSING lease以外の同一state更新、非retryable/terminal rowの再更新を拒否する。
- R22 direct regressionは`G2-ASG-14..16`、`G2-FK-01..03`、`G2-OP-01..06`、`G2-MIG-13..20`とし、
  `ComplianceG2MapperContractTest`、H2/MySQLのslot・microsecond半開区間回帰、Flyway MySQL metadata/FK/trigger/operation retry smoke、
  approval targetの孤立・cross-tenant、status→mappingのsame/cross-tenant direct SQL、同名誤定義index、同名誤定義CHECK、
  失敗DBをcleanせずにforward repairして同一DBでV102を再実行する履歴・FK・trigger検証、operation claim初期値
  （retryable/attempt/version/deleted各不正値を個別に含む）とresult状態行列の不正INSERT/正規CASを含むforward repair
  fail-closed smokeで検証する。


## 派遣法対応（#1019 総括）の実装メモ

- #1020（HK-01）: 就業事業所は `m_workplace` 1行1事業所とし、組織単位を子表 `m_workplace_unit` へ分離した
  （旧 `organization_unit` 列は残し、既存値を子表へ移行。profile の `workplace_unit_id` 未選択時は旧列を使う）。
  派遣先からの抵触日通知は追記専用 `t_workplace_limitation_notice` に残す（計算での使用は #1025）。
  派遣元事業所は `m_dispatch_office`（許可番号・許可有効期間末日・事業年度末月・既定）で持ち、
  帳票の派遣元名称・住所・代表者は発行法人プロフィール（`IssuerProfileService#resolve`）を正本とする。
  snapshot の再作成判定は profile 本体に加え印字値全部（派遣元名称/住所/代表者/事業所/許可番号、
  派遣先会社名、就業事業所・組織単位の名称/住所/電話/長の職名）の hash で行い、既存 snapshot 行は書き換えない。
  「派遣管理」メニュー（`/dispatch-management`）は管理者・HR のみ（賃金・待遇・苦情を扱うため）。
- #1022（HK-03）: 苦情・教育訓練・キャリアコンサルティング・雇用安定措置の記録は、V84の4表へ
  V244で列を足して画面から入力・訂正・取消できるようにした（追記専用。訂正は CORRECTED、
  取消は CANCELLED の新しい行で理由必須、一覧は最後の有効行だけ、履歴で元の行までたどれる）。
  苦情は `case_id` で受付と処理をつなぎ、教育訓練・相談は `contract_id` をNULL可にして
  派遣の前・合間の分も要員起点で残せる。雇用安定措置は希望聴取と措置を分け、4号の
  教育訓練・紹介予定派遣・その他と、見込み期間の区分A・B・Cを持つ。記録のある契約は
  削除できず（取消済みも数える）、契約への外部キーは RESTRICT。権限は管理者・HRが全部、
  マネージャーは区分と日付だけ（本文を応答に含めない）、営業・要員は403。本文は
  通知・監査ログ・エラー文・アプリログへ入れない。台帳への表示は #1023 で行うため、
  `GATE-T066-HISTORY` は台帳側と残りの履歴（紹介予定・紛争防止・差異通知）がそろうまで残す。

- #1026（HK-07）: 均等・均衡待遇。待遇方式は選択式（労使協定方式／派遣先均等・均衡方式）で、
  旧自由入力は残して選び直しを求める。労使協定台帳 `m_labor_agreement`（派遣管理タブ、
  終了90・60・30日前HR通知、一般賃金年度が前年度以前なら注意、終了から3年削除不可）、
  派遣先待遇情報 `t_client_treatment_info`（変更は新行、開始日までに無ければ指摘）、
  明示書2種（雇入れ時 `HIRING_TREATMENT_STATEMENT` は契約なしで要員だけで作成可、
  派遣時 `DISPATCH_TREATMENT_STATEMENT` は未交付なら指摘。どちらも「説明を求めることができる」
  旨と申出先を必ず印字し、PDFは日本語固定）、説明記録 `t_treatment_explanation_history`
  （追記専用・訂正は新行）を追加した。待遇値（昇給・退職手当・賞与の有無、賃金の決定、休暇、
  苦情の処理、申出先、協定対象か否か、対象協定）は雇用条件へ列追加した。
  権限は管理者・HRのみ。マネージャーは方式と協定期限だけ、営業は協定対象か否かだけ、
  本人の明示書は本人だけ。明示書等の保存年数は初期値3年とし、明示書2種と説明資料は
  #1520 で退職の日から5年に決めた。雇入れ時明示書は就業事業所が無いため、生成前確認のうち
  責任者割当確認は対象外とし、mapping・承認・hash・必須項目確認は外していない。

- #1519: 労使協定の期間中に4月1日をまたぐとき、次の年度の一般賃金との確認を促す。
  4月1日の90・60・30日前にHRへ通知し（同じ段階は1回だけ、年度ごと）、確認の記録は
  `t_labor_agreement_wage_check`（年度・確認日・確認者・結果・確認書PDF。追記専用で最後の行が有効）
  に残す。「同等以上」と確認書PDFの両方がそろうまでその年度は未確認のまま。締結時の年度は
  `m_labor_agreement.concluded_wage_fiscal_year` に固定し、協定の年度を後から書き換えても
  未確認は消えない。下回った場合は確認済みにせず、契約の点検と期限一覧に締結し直しを出す。
  締結し直しの期限は適用の前日の3月31日とし、通知・点検・期限一覧に同じ日を書く。
  確認書は協定と同じく有効期間の終了から3年残す。締結し直さずに使う協定は、
  確認書も事業報告書へ添付する案内を出す（2026-12-27 の回答で決定）。

- #1520: 待遇の書類（雇入れ時明示書・派遣時明示書・待遇の説明資料）の保存期間は、どれも退職日
  （`RESIGNATION_DATE`）から5年とする（2026-12-27 の回答で決定。労働条件通知書と同じ）。派遣が終わっても
  在職中は期限を空にし、廃棄の候補にしない。退職の完了・夜の保存期限jobで期限をそろえ、今の期限より
  早くはしない。復職すれば空に戻す。3種類とも本人の文書として要員へ紐付くため、退職日は要員から読む。
  登録済みの文書は V279 で直す（廃棄済み・取消済みは変えず、法的保全中は期限だけそろえる）。
  法令がこの3種類に5年を定めていると確かめたものではなく、早すぎる廃棄を避けるための運用の決定。
- #1521: 事業報告の「同じ職場に1年以上派遣見込み」は、就業事業所と組織単位の組ごとに派遣契約の期間を
  足して1年以上かで数える（`DispatchAnnualReportCalculator.totalsOneYear`）。重なりは1回、空白は足さない。
  組織単位の比べ方は抵触日の計算と同じ `LimitationDateCalculator.samePersonalScope`。組織単位の分からない
  契約の扱いで結果が変わる人は人数に入れず、不足（`MISSING_WORKPLACE_UNIT`）に出す。
  初期値（要確認）: 空白が3か月を超えても前の期間を足す。終了日の無い契約は年度の末日までで数え、
  まだ契約の無い予定は入れない。

- #1027（HK-08）: マージン率等の情報提供（派遣法23条5項）。賃金月次
  `t_dispatch_wage_monthly`（要員・契約任意・対象月・賃金総額・対象労働時間・
  入れ方CSV/手入力/freee・備考。派遣の分だけを入れてもらい自動按分しない。
  賞与は支払月。CSVは見本DL・行ごと誤り表示・1行でも誤りなら全件不取込・
  自然キーhashで再取込冪等）を新設した。集計は派遣元事業所×事業年度
  （事業年度末月から範囲を決める）で確定済み作業実績と賃金月次から計算し、
  派遣労働者数（直近か6月1日か、いつの数かを明記）・派遣先数・料金/賃金平均
  （1人1日8時間換算、合計÷総労働時間×8、四捨五入）・マージン率（丸めた
  平均から計算、小数第1位）を出す。賃金なし人・月と実績未確定月が残る間は
  確定できず、労働時間0は「実績なし」。確定snapshot
  `t_dispatch_margin_snapshot` に数字・説明文（協定の有無/範囲/有効期間末・
  教育訓練・相談窓口・その他）・元データhash・版を固定し、確定後に元が
  変われば知らせて公開版は変えず新版を作る。出力は貼り付けHTML断片
  （エスケープ）・PDF・CSVのみで公開ページは作らず、個人名・派遣先名・
  個人賃金を含めない。2人以下は確定前に注意を表示し、公開日・URL・公開者を
  記録し、協定期限変更で出し直しを知らせる。事業年度終了から設定月数
  （初期値1か月）未確定ならHRへ通知する。場所は派遣管理「情報提供」タブ、
  管理者・HRのみ。賃金一覧・取込は監査ログに残すが金額は書かない。
  料金の平均額は初期値を税込みとし、税抜き前提の `billing_amount` を設定税率で
  換算して画面・出力に税込/税抜を明記する（税込・税抜の扱いと税率は設定で
  変更可。社労士・労働局への確認点）。
  - #1522: 賃金の入力の案内（画面・CSV見本の備考）に、有給休暇は賃金と時間の両方を入れることを足した。
    計算式とCSVの見出しは変えない。通勤手当は定額・実費・定期券のどれもすべて賃金に含め（出張・業務の移動の
    交通費は含めない）、情報提供と事業報告は同じ賃金から計算する（2026-12-27 の回答で決定）。
  - #1523: 公開の記録は `t_dispatch_margin_publication` に分け、確定snapshot 1件に場所の種類（会社のサイト・
    人材サービス総合サイト・その他）・公開した日・URL・記録した人を何件でも付ける。同時に触ったときの確認は
    確定snapshotの `version` で行い、足す・直す・消すのどれでも進める。移行した記録の種類は分からないため
    「種類の記録なし」とし、直すときに選んでもらう。事業報告の「情報提供の方法」は、公開した日のある最新の版に
    URLのある記録が1件でもあればインターネットとする。

- #1028（HK-09）: 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限
  （派遣法23条・23条の2、施行規則17条・17条の2・18条の3）。1〜6面は直前に
  終わった事業年度の実績、7〜9面は6月1日（土曜6月3日・日曜6月2日）の状況で、
  第2面の人数は事業年度の末日の実人数。業務の分類は日本標準職業分類の中分類
  master（様式年度別）から契約profileで選び、空の契約は一覧で知らせる。
  分類別人数・売上高（税込み）・派遣先事業所数・契約期間別件数・取引額上位5社・
  業務別料金賃金（8時間平均・税込み・全業務は単純平均）・雇用安定措置
  （A・B・Cと1〜4号）・教育訓練（計画・有給・無償のみ基準合計、1人時間は
  小数点以下切捨て）・第2面訓練（小数第2位四捨五入）・情報提供・相談・
  期間制限対象外の理由別・保険を集計し、紹介予定・海外・全労働者・請負売上・
  相談窓口などは手入力（紹介予定・海外は既定0）。数えられないものは推測で
  埋めず不足一覧を先に出し、不足が残る間は確定できない。手修正は理由付きで
  計算値と並べて残す。年8時間に足りない人（1年以上の見込み）も一覧に出す。
  確定snapshotに面・欄番号付きの数字・様式の版（年度）・欄並び・元データhashを
  固定し、様式PDFへ直接は書かず書き写し用Excel（文字列の数式化防止）を出す。
  収支決算書（様式第12号）は期限表示のみ。関係派遣先（様式第12号-2）は
  顧客の関係派遣先の印と派遣先別労働時間から割合（関係時間÷全時間、百分率で
  小数第2位以下切捨て、上限80%、60歳以上の定年退職者分は手入力で除外）を出す。
  期限は様式第11号が6月30日（土曜7月2日・日曜7月1日）、他2つは事業年度終了
  から3か月以内で、60・30・7日前に管理者とHRへ知らせる。提出済みは人が
  日付と受付番号を入れて付け、システムは自分で付けない。実績が無くても
  0と「労働者派遣事業の実績無」で出せる。場所は派遣管理「事業報告」タブ、
  管理者・HRのみ（他は403）。Excel出力は監査ログに残すが金額は書かない。
  令和9年度の様式・業務分類の選び方・関係派遣先が無い場合の書き方は
  社労士・労働局への確認点。
