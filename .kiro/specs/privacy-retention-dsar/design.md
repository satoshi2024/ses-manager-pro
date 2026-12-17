# privacy-retention-dsar 設計（Discovery / Dry-run increment）

> **読み方（2026-12-17）**: 本人請求（DSAR）は PR #695 で撤去した（2026-12-16。V222）。本書の DSAR に関する記述は当時の記録で、今の動きではない。保存期間と保全は今も有効。

> **読み方（2026-11-30。ENT-FE-C4）**: 本書の D-01〜D-09・DG-07 の「署名」「受理」は、機能を開く条件としては廃止した（利用者決定 2026-11-29 `feature-enablement-console` D-11・D-12）。今の扱いと読み替えの表は [`production-bridge-phased-plan.md`](production-bridge-phased-plan.md) §0 の「現在の扱い」。業務の中の二人の確認の扱いは下の読み方（2026-12-17）を見る。NF08 の承認・署名は対象ではない。

> **読み方（2026-12-17。#696・#701）**: privacy-admin は1名で運用でき、業務の中の二人の確認（hold の解除の要求者・発行者・承認者と開始者との分離、保存期間の規則の登録者と有効化者、envelope の申請者と承認者）は既定では求めない（設定 `PRIVACY_TWO_PERSON_RULE_ENABLED`、既定 `false`。`true` で従来の別人が必要な規則に戻る）。本文に「privacy-admin 2名以上」「hold の解除・policy の有効化は別人でなければならない」「SoD 権限未承認」と読める記述が残っていても、今の仕様ではない。本人請求（DSAR）の二人の確認（準備者と承認者、開示 package の作成者と承認者）と日常の管理者2名以上の規則は変えていない。法務の承認は未取得のままである。

## 2026-11-14 production bridge 段階計画の設計正本

依頼者の決定 Q-1 / Q-7 / Q-8（2026-11-14）と B-NF07-1 / B-NF07-2（2026-11-13）に基づく production bridge（W-1〜W-12）の段階実施は、次の文書を正本とする。

- [`production-bridge-phased-plan.md`](production-bridge-phased-plan.md): W-1〜W-13 と batch の対応、第1期 batch（W3-14「F1 + PERM」、NF07-F2、NF07-A1J、NF07-A1H、NF07-A2a、NF07-A2b）と署名後 batch、F1 の DDL 草案、flag と UNKNOWN の扱い、W-5 権限設計、署名項目ごとの開放手順、NF08 との関係、署名前実装のリスク。
- [`journal-witness-grant-design.md`](journal-witness-grant-design.md): W-6 Journal/Witness インスタンスの設定契約、W-12 の最小 SQL 権限 GRANT 設計案。
- [`policy-source-catalog-wiring-plan.md`](policy-source-catalog-wiring-plan.md): current policy source / catalog の port 契約と負例（2026-11-04 作成、2026-11-14 取込）。
- [`status-alignment.md`](status-alignment.md): spec 内の状態記述 21 件の整合一覧。

下記 §3 の候補表は W3-14 で実装する（disposition job 表は B1 へ移す）。§8 の非採用事項は、Q-8 により「実装着手」については解除し、「本番開放」については維持する。

## 2026-10-26 本番接線・意思決定契約および純粋カーネル抽出の設計正本

合成基盤から本番能力への接線（Wiring）および意思決定契約（Decision Contract）の設計正本は、[`prod-wiring-decision-contract.md`](prod-wiring-decision-contract.md) に定める。また、その第一弾となる純粋検証カーネル抽出の具体的実施設計は [`pure-policy-verification-kernel-plan.md`](pure-policy-verification-kernel-plan.md) に定める。
Astra/総括によるP1指摘を受け、OidcLoginUser認証バインディング優先テナント解決・クレーム一致性検査・拒絶条件の厳格化、ログ証跡表現是正（アプリDB書き込みなし）、純粋検証カーネル分離（`PurePolicyVerificationKernel`）と独立本番入口（合成環境守衛 `SyntheticEnvironmentGuard` の完全維持と正常prod拒絶の尊重）、完全0 DB書込（DB監査永続化はPhase 5延期）、LoginUser/OidcLoginUser/ExternalApiPrincipal/サービス身元の厳格マッピング（同名短絡マッピング禁止・昇格禁止・各種拒絶受入条件）、歴史スキャン統計分離（180表/254表、対象SHA完了判定ゲート必須化）、機能フラグ未実装明記（実ガード及び破壊的能力欠落に依拠）、下流モジュール（NF03/NF08）依存契約（日常業務非封鎖・外送絶対禁止）、人手意思決定チェックリスト（提議≠承認）、および最小実装順序を規定する。実処分・外送・本番書込・環境ガード解除は含まない。

## 2026-10-01 新incrementの設計正本

下記Discovery/DEV-0/D0設計は歴史scopeとして保持する。新SYNTHETIC_FOUNDATIONは
`synthetic-foundation.md` SF-01〜05、SF-03a、SF-04aを正本とする。Astraは計画固定Head
`f007ef9aecc01e5cbf79bc02e595eb64a2bfe19b`を技術Plan PASSと判定した。実装Reviewと全人手gateは別途必要である。
実処分/実PII/外部provider/正式Legal承認をこの変更で許可しない。

| 資源 | 状態遷移 | 原子性・失敗時動作 |
|---|---|---|
| case | REQUESTED→RESOLVED→PREVIEWED→APPROVAL_PENDING→APPROVED | 版付きsubject/対象hash/policyを固定。変更で承認失効 |
| local action | APPROVED→CLAIMED→AUTHORIZATION_PENDING | DB lease generation/CAS。外部I/OをDB lock保持中に実行しない |
| journal action | NONE→DISPATCH_AUTHORIZED | hold/期限/署名/対象revisionと同subject sequenceを検証しintentをatomic append。ACK前呼出禁止 |
| external action | DISPATCH_AUTHORIZED→EXECUTING→CONFIRMED/UNKNOWN/PARTIAL_FAILED | 認可receiptを検証し、安定keyで実行・照会。未知結果を成功/未実行としない |
| hold | NONE/RELEASED→ACTIVE→RELEASED | 独立journalのdurable appendが正本。DBはprojection。解除は権限/署名/expected revisionが必要（SoD は二人の確認を求める設定の間だけ。既定は1名でよい） |
| restore | QUARANTINED→REPLAYING→VERIFIED | 独立watermark、intent/receipt、holdを照合。欠落/gap/未知結果はQUARANTINED維持 |

dispatch認可commitが外部操作とholdの線形化点である。認可後のholdでは既認可操作をin-flightとして扱う。
取消receiptがない操作を取消済みにしない。必要なpolicy整合モデルを実providerが満たさなければ有効化不可。
独立journalは旧DB/object snapshotと別の保護領域で、単なる非同期audit logではない。
provider成功〜receipt前crashは先行intentで検出する。holdはjournal ACK先行、local projection後追いとする。
不明ACK・不一致・journal障害時はdefault deny。詳細な拒否・再適用・署名境界は正本文書に従う。

## 1. 設計方針

この設計はNF-07の候補要求を、DG-07未完了の安全境界内で観測可能にするためのものだ。今回の成果物は `pii-inventory.md` と offline dry-run のみで、Spring bean、controller、mapper、migration、scheduler、storage writer、外部HTTP clientを追加しない。

既存実装の再利用候補は以下のとおりである。

- `FileReferenceProvider` と `FileScopeValidationService`: file/objectの参照元とscopeを漏れなく列挙する基盤。ただし現状のcleanupには物理削除経路があるため、NF-07のDSAR処分へ直接接続しない。
- `DocumentRetentionJob`、`t_document`、`t_document_version`、`t_document_disposal_request`: 法定文書の候補抽出・承認モデル。`retention_until IS NULL`、hold、原本/版/hashを維持し、別のDSAR処分経路で上書きしない。
- `ApiAuditFilter`、`t_audit_log`、`t_document_access_log`、`t_portal_access_log`: auditはappend-only/保持対象としてinventoryする。auditを本人請求の通常削除対象にしない。
- `g10-allowlist.json`、`t_ai_recommendation_run`、legacy `t_ai_log`: AI送信/保存のallow-listと二重保存を別要素としてinventoryする。GATE-S17-G10-PROD未完了のため実provider呼出しはしない。
- `DataScopeService`、`OrganizationScopeService`、`FileScopeValidationService`: subject×operation×scopeを共通解決する候補。list/detail/count/export/download/notification/scheduler/async/cache/providerを同一scopeに揃える。

## 2. inventoryの正規形

各行は次のschemaで管理する。raw値ではなく、field名、固定ID、hash、状態だけを扱う。

```text
dataElementId
storageKind: DB_COLUMN | FILE_OBJECT | AI_PAYLOAD | LOG_OR_BACKUP
storageRef: table.column / provider.object-kind / payload.field
dataClass
ownerState / ownerRef
purpose
collectionTrigger
retentionState / retentionRule / retentionUntilSource
holdState / blockerState
dispositionMethod
dsarProvider
policyStatus: CONFIRMED_TECHNICAL | PROVISIONAL | UNKNOWN
evidence
```

`CONFIRMED_TECHNICAL` はコード/schemaに存在する事実であり、法的保存義務の承認を意味しない。owner、purpose、retention、triggerのどれかがDG-07で未承認なら `UNKNOWN` または `PROVISIONAL` とする。

## 3. 将来F1のcatalog/policy/hold/request/job（今回は未実装）

requirements/designの候補には次のテーブルを置くが、今回のbranchにはDDLを追加しない。（2026-11-14: W3-14 で `t_disposition_job` / `t_disposition_item` 以外を実装する計画とした。列の草案は production-bridge-phased-plan.md §3.1、disposition 表は同 §4 の B1）

| 候補テーブル | 責務 | fail-closed条件 |
|---|---|---|
| `m_pii_data_element` | DB/file/AI要素とprovider、scope、owner、purposeのcatalog | source/provider未登録、owner未確定 |
| `m_retention_policy` | versioned policy、trigger、期間、approved decision | policy未承認、trigger計算不能、期限NULL |
| `t_legal_hold` | holdの対象、開始/解除、authority、根拠 | hold状態不明、解除権限/二者承認不明 |
| `t_privacy_request` | request/case、本人確認、期限、owner、decision、delivery（本人請求の画面・流れは PR #695 で撤去。表は DROP せず残る） | 本人確認未完、期限/owner不明 |
| `t_privacy_request_subject_link` | 1 requestとverified subjectの明示link | 同姓同名/複数候補/人のresolutionなし |
| `t_privacy_action` | search/export/restrict/anonymize/disposeのclaimとevidence | scope外、第三者redaction不能、CAS失敗 |
| `t_disposition_job` / `t_disposition_item` | batch、再送、部分失敗、誤対象取消、flag/approval | idempotencyなし、対象snapshotなし、flag OFF |

物理backup、read replica、filesystem quarantine/published、外部providerの二次コピーは、DB catalogの子行ではなく独立providerとして列挙し、scope確認不能なら呼び出さない。

## 4. 時間とas-of（platform-invariants準拠）

| 対象 | 正規化 | 判定規則 |
|---|---|---|
| request/action timestamp | `Instant` | API/auditの実時刻。画面表示はtenant timezoneへ変換 |
| retention trigger/date | `LocalDate` | tenant/business timezoneでinclusiveに計算し、policy versionとsnapshotする |
| dry-run | 明示入力の `asOf` | current clockを使わず再現可能にする。`retentionUntil <= asOf` のみを期限到来候補とする |
| policy effective range | `valid_from` / `valid_to` | 境界を含む。複数policyが重なる場合は一意に解決できずUNKNOWN |
| `retention_until = NULL` | unknown | 文書archiveの既存規約どおり、期限未確定として候補にしない |

## 5. subject × operation × scope（本人請求（DSAR）の行は撤去済み。PR #695、2026-12-16）

| subject/operation | scope source | 許可条件 | unknown/blocked時 |
|---|---|---|---|
| 本人確認 | verified credential + human resolution | requestのsubject linkが一意 | 同姓同名/未確認はBLOCKED。自動統合しない |
| DB search | table provider + `DataScopeService` | request subjectかつprovider in-scope | provider未登録/scope不明はUNKNOWN、scope外はBLOCKED |
| file search/download/export | `FileReferenceProvider` + `FileScopeValidationService` | registered object、scan clean、業務link scope許可 | unknown reference、scan未完、第三者混在はBLOCKED |
| AI payload search | G10 catalog + run/log provider | allow-list fieldとapproved request scope | raw prompt/外部providerは送信しない。legacy不明はUNKNOWN |
| export | subject-specific projection + third-party redactor | 必須redaction成功、監査可能 | redaction不能はBLOCKED。第三者を出さない |
| disposition | policy/hold/audit/business resolver | approved policy、期限到来、holdなし、二者承認、flag ON | 今回は常に実行なし。gate未完はBLOCKED |

同一subjectでも、一覧・詳細・count・export・download・通知・scheduler・async/cache・backup restore後の再計算に異なる母集団を作らない。scopeを作れない処理は安全側で空集合/blockedにする。

## 6. state / competition

| 状態 | 遷移条件 | 競合/再送規則 |
|---|---|---|
| `RECEIVED` | request受付 | external provider呼出し前にscopeを固定 |
| `IDENTITY_PENDING` | 本人確認/人のresolution待ち | 同姓同名は候補を結合せず、reviewerの明示選択が必要 |
| `SCOPED` | subject/provider/scope snapshot確定 | snapshot hashを保持し、変更後に再利用しない |
| `DRY_RUN` | read-only判定完了 | 再実行可能。sourceへwriteしない |
| `CANDIDATE` | policy/期限/blocker checkが全てPASS | 処分許可ではない。approval/claim前提 |
| `BLOCKED` | hold/legal/audit/business/scope/identity等を検出 | blocker解除までは再試行してもwriteしない |
| `UNKNOWN` |必要な状態・policy・providerが未確定 | 人の確認またはpolicy登録後に再計算 |
| `APPROVAL_PENDING` | 将来、二者承認へ進む | requesterとapproverを分離し、CASで一度だけ進める |
| `ACTION_SUCCEEDED` / `PARTIAL_FAILURE` | 将来の対象単位action | item idempotency、再送、取消、backup/evidence確認 |

`CANDIDATE` と `APPROVAL_PENDING` を混同しない。現在は `CANDIDATE` の表示までで停止する。

## 7. dry-run入力・出力契約

入力は `tools/privacy-retention-dsar/dry-run-fixture.json` のようなredacted snapshotだけとする。最低限、次を含む。

- 固定 `asOf`、request/scope ID、provider scope。
- owner/purpose/trigger/policyの確認状態。
- `retentionUntil`、hold、legal retention、audit、active business blocker。
- identity resolution（`VERIFIED` / `AMBIGUOUS` / `UNVERIFIED`）。
- candidateのdataElementIdと、処分方式のラベル。raw値は不可。

出力はsummaryと各elementの`candidateKey`、`dataElementId`、status、理由、providerCallCountだけとし、個人値を出さない。出力先はstdoutのみで、レポートファイルを作らない。

## 8. 今回の非採用事項

- F1 DDLやMyBatis entity/mapper。
- provider interfaceの本番接続、外部AI/CloudSign/freeeへの検索。
- dashboard/approval UI、request受付、export ZIP/PDF。
- anonymize/delete/restrict writer、batch scheduler、backup restore操作。
- 法務、HR、税務、外部専門家の判断を代替するルール。

これらはDG-07と外部/社内gateがPASSし、approved scope/policyが実値になった後に、別task・別commit・別Reviewで再計画する。（2026-11-14: Q-8 により、値UNKNOWN・flag OFF・未知は一律拒否の形での実装着手は署名前でも可とし、再計画は production-bridge-phased-plan.md で行った。anonymize/delete/restrict writer と処分 batch は Q-1 により署名後の B1。本番開放の条件は本節のとおり維持する）

## 9. gate evidence validator

`tools/privacy-retention-dsar/gate-evidence-validator.ps1` は開発側のhard-stop検証器である。入力JSONに承認・gate recordが無い場合、またはrequired fieldがplaceholder/UNKNOWN/BLOCKEDの場合は、承認を補完せずexit code 2を返す。既存のread-only coverage scannerを子プロセスで実行し、policy unknownを0件まで閉じること、構造coverageのmissing/extraを0件にすること、plan/tasks/review-ledgerが停止状態を維持すること、専用branchのclean・local/remote Head一致を確認する。

validatorはJSON、spec、inventory、git metadataしか読み込まず、DB、file、backup/replica、HTTP、external providerへの接続や書込みを持たない。形式上の証跡が揃った場合も、出力は`EVIDENCE_PRESENT_REQUIRES_INDEPENDENT_REVIEW`に留まり、PLAN/IMPLEMENTATION PASS、法的承認、F1-M開始、production flag、PR作成を許可しない。外部Reviewの判定はimplementation-owned ledgerへ転記しない。
