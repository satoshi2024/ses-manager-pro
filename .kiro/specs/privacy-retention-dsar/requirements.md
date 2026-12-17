# privacy-retention-dsar 要件

> **読み方（2026-12-17）**: 本人請求（DSAR）は PR #695 で撤去した（2026-12-16。V222）。本書の DSAR に関する記述は当時の記録で、今の動きではない。保存期間と保全は今も有効。

> **読み方（2026-11-30。ENT-FE-C4）**: 本書の D-01〜D-09・DG-07 の「署名」「受理」は、機能を開く条件としては廃止した（利用者決定 2026-11-29 `feature-enablement-console` D-11・D-12）。今の扱いと読み替えの表は [`production-bridge-phased-plan.md`](production-bridge-phased-plan.md) §0 の「現在の扱い」。業務の中の二人の確認の扱いは下の読み方（2026-12-17）を見る。NF08 の承認・署名は対象ではない。

> **読み方（2026-12-17。#696・#701）**: privacy-admin は1名で運用でき、業務の中の二人の確認（hold の解除の要求者・発行者・承認者と開始者との分離、保存期間の規則の登録者と有効化者、envelope の申請者と承認者）は既定では求めない（設定 `PRIVACY_TWO_PERSON_RULE_ENABLED`、既定 `false`。`true` で従来の別人が必要な規則に戻る）。本文に「privacy-admin 2名以上」「hold の解除・policy の有効化は別人でなければならない」「SoD 権限未承認」と読める記述が残っていても、今の仕様ではない。本人請求（DSAR）の二人の確認（準備者と承認者、開示 package の作成者と承認者）と日常の管理者2名以上の規則は変えていない。法務の承認は未取得のままである。

## 2026-11-14 production bridge 段階化（W3-04 NF07-P）

依頼者の決定 B-NF07-1 / B-NF07-2（2026-11-13）と Q-1 / Q-7 / Q-8（2026-11-14）により、production bridge（W-1〜W-12）を段階化して実装する。第1期は F1（表・読み取り専用 policy source Bean・flag OFF）、W-5 権限、A1 保全hold、A2 DSAR（半手動）とし、B1 自動処分と B2 recovery は署名後とする。D-01〜D-09 / DG-07 の署名前でも、値UNKNOWN・flag OFF・未知は一律拒否の形でコードをマージしてよい（Q-8）。この決定は tasks.md「F1〜M（DG-07完了まで実装禁止）」の**実装着手の停止条件だけ**を上書きし、本番開放（flag ON、実PIIの処理、処分、DSAR成果物の交付、外部送信）の停止条件は維持する。下記の要求・承認状態・placeholderは変更しない。

- 段階計画の正本: [`production-bridge-phased-plan.md`](production-bridge-phased-plan.md)
- Journal/Witness 設定契約と GRANT 設計案: [`journal-witness-grant-design.md`](journal-witness-grant-design.md)
- 状態文書の整合一覧（21件）: [`status-alignment.md`](status-alignment.md)

## 2026-10-01 SYNTHETIC_FOUNDATION increment

初期技術base `1443fb68943849a3260d7ebe005259f3eb609d60`、branch `codex/snf-prod-nf07-foundation-plan`。
依頼者の技術選定・隔離開発の委任に基づく新incrementであり、下記の旧DEV-0/D0承認とFull Feature/Production
の停止条件を履歴として維持する。正式Privacy Owner、DG-07、法的policy、実処分・交付の承認は未完了。
新incrementの正本は`synthetic-foundation.md`で、Astraは固定計画Head
`f007ef9aecc01e5cbf79bc02e595eb64a2bfe19b`を技術Plan PASSと判定した。
SF-W1は実装済み。実装側記録では固定Head `6ec4ca2837502b9defc33a7a4fe938b5e9d3ecd9` をAstraが限定CODE PASS（対象3 class 18/0/0/0）としたが、repo内に独立Review記録は無く、正式verdictは外部記録で確認する（2026-11-14 状態整合、[`status-alignment.md`](status-alignment.md) C-04）。
この判定はDG-07、実PII、法的policy、実処分/交付、本番承認を許可しない。

- SF-R1: generated fixture、独立temporary DB/object store/journal、test-only authority/provider、
  active/default prodおよびprod,test拒否を強制し、実datasource/path/credentialへ切替できない。
- SF-R2: policy approvalとcase approvalを別signature envelopeとして検証し、schema version `1`以外を拒否する。issuer/scope/tenant/subject/
  action/version/hash/失効/期限/SoDのどれかが不明なら拒否し、approved booleanを信用しない。
- SF-R3: holdとDISPATCH_AUTHORIZEDを独立journalの同一subject sequence/CASで直列化する。
  前者が先なら外部呼出0、後者が先ならin-flight事実を保存して後続を止める。
  実実行前までの取消を要求するpolicyはprovider cancellation/fencingなしでは対応不可とする。
- SF-R4: 不可逆操作より先にintentと認可receiptを独立journalへdurable保存する。receipt未記録のintentは
  restore後もUNKNOWN/quarantineであり、未実行とは推測しない。holdもjournal ACKを先行させる。
- SF-R5: restoreはread-only/quarantineで開始し、信頼watermarkまでのhold/intent/receiptを冪等再適用する。
  journal欠落/改竄/gap/遅延/ACK不明/DB projection不一致なら公開とwrite-enableを禁止する。
- SF-R6: NF03/NF08は未承認policyでretention/処分/外送を有効化しない。技術上の現在値を法的期間に変換しない。

synthetic protocolの技術Plan PASS後に隔離環境の実装を進められるが、旧DG-07/F1-M全体やproductionのPASSを意味しない。
現時点の準備許可は文書・型/純状態機械/拒否契約・合成fixture設計までで、worker/処分/復元実装は技術Review待ち。

## 0. 承認状態と今回の実装境界

開発段階のdecision `NF07-DEV-GATE-20260828`（Decision source: `依頼者によるdevelopment-only technical authorization`）により、DEV-0/D0 scopeだけが `APPROVED_DEV_ONLY` である。Owner roleは `Project Maintainer（development-only）`、正式Privacy Ownerは `UNASSIGNED_UNTIL_PRE_PRODUCTION` である。このdecisionは法的結論や本番承認ではない。

| 項目 | 現在値 | 判定 |
|---|---|---|
| DEV-0/D0 technical scope | `Task 0`、`D0`、`0.3`、`0.5` | `APPROVED_DEV_ONLY`。synthetic/redacted only、external I/O/provider/write/destructive operationは禁止 |
| Full Feature / Production approved policy/scope | `<APPROVED_SCOPE>`（未置換） | `BLOCKED`。処分対象の範囲を確定できない |
| Privacy owner | `UNASSIGNED_UNTIL_PRE_PRODUCTION` | development-only Owner role以外は未定。正式責任者を推測しない |
| Base commit / branch | 承認値は未提供（`<BASE_COMMIT>` / `<BASE_BRANCH>`） | 技術比較baseは `origin/main@f131f51c50dbfb68ffc8e71878da52947560c80e`、開始時merge-baseは `0333b0a4afadef42639bad27e1ae443758f9804f`。これは承認済みBaseではなく、decision evidenceがないためrebase/PLAN PASSを行わない。後続incrementの `1443fb68`（SF）、`7e1a9cdf`（Batch 4a）、`73aa7000` / `1be03bea`（統合候補）も全て技術比較baseであり、approved Baseではない（2026-11-14、C-16） |
| NF-07 | CANDIDATE | 開発用decisionはDEV-0/D0だけを許可し、承認済み要求・本番承認ではない。承認面はCANDIDATEのまま。技術面は合成基盤（`com.ses.privacy.foundation` 68 main class）が統合済みで、production bridgeは未接続（2026-11-14、C-01） |
| DG-07 | 未完了 | 保持期間、法的根拠、hold権限、二者承認、法務/HR/税務責任者が未確定 |
| 外部専門家 / 社内責任者 gate | 未完了 | 本番処分を許可しない |
| 処分 feature flag | 未導入。将来の既定値は OFF とする | 今回は処分経路を追加しない。2026-11-14 の段階計画で `privacy.retention.enabled` / `privacy.dsar.enabled`（既定OFF）を W3-14 で導入する予定とした（[`production-bridge-phased-plan.md`](production-bridge-phased-plan.md) §5）。処分経路は署名後のB1まで追加しない |

DG-07 および外部専門家/社内責任者 gate が完了していないため、このincrementはDEV-0/D0の技術的範囲として以下だけを対象とする。

1. 既存schema、ファイル参照、AI allow-list、監査/保持実装からの read-only PII inventory。
2. 事前に匿名化・マスクした fixture を読む offline dry-run。DB、filesystem、外部providerへ接続しない。
3. 今後のF1以降を停止状態で記録した requirements/design/tasks、completion mapping、Review handoff。DEV-0/D0 scopeに限り、synthetic/redacted fixtureを用いた独立Implementation Reviewを依頼できる。

削除、物理削除、論理削除、匿名化、値の上書き、providerへのDSAR検索/通知は今回実装・実行しない。

## 1. 用語と安全原則

- **PII**: 個人を直接または他の要素と組み合わせて識別できる値。氏名、連絡先、住所、顔写真、自由記述、採用/勤怠/給与/健康・相談情報、認証情報、識別子のsnapshotを含む。
- **処分**: 物理削除、論理削除、匿名化、restrict、binary purgeを区別する。処分の可否はシステムが法的判断しない。
- **hold**: legal hold、監査保持、紛争/調査、法定保存、active business blockerを含む停止理由。確認不能もfail-closedとする。
- **本人請求provider（撤去済み。PR #695）**: 本番のDB/table、file store、AI legacy log、バックアップ/replica、外部連携を、認証済みrequest scopeに従って検索する担当adapter。scope外providerは呼び出さない。
- **同姓同名**: name一致を本人識別に使わない。identity verificationが完了し、曖昧性を人がresolutionするまで blocked とする。

## 2. 要件

### PR-R1 PII catalog と retention policy

1. システムは、table/column、file/object、AI payload field の各単位で、`dataElementId`、owner、purpose、collection/trigger、retention、hold、disposition method、DSAR provider、evidence、policy statusを記録できなければならない。
2. retention は「保持期間」と「起算trigger」を分離し、policy version、承認者、承認日時、適用開始を持つ。値が未確定、provisional、または起算日を計算できない場合は、処分候補にしない。
3. 法定文書、監査ログ、認証/セキュリティ証跡、バックアップ/replica、契約・請求・勤怠・税務・採用の保持判断は、各既存specと矛盾してはならない。未確定事項は `UNKNOWN` として残す。
4. AIについては `.kiro/specs/ai-feedback-learning/g10-allowlist.json` を正本とし、allow-list、provider retention、raw prompt 0日、redacted summary 730日、legacy `t_ai_log` 30日という既存値を「技術上の現状」として記録する。ただし法的な承認済み保存期間とは扱わない。
5. システムは全migrationのtable/column、全entityの`@TableName`、provider/gateway/file/AI egress・log・cache・index・export・backup・replica候補の機械的coverage結果を、対象件数、column件数、provider候補件数、inventory hash、source manifest hash、生成時点、未マップ件数とともに記録しなければならない。未マップまたはwildcard/group表記だけの対象は `UNKNOWN/BLOCKED` とし、PR-R1を完全達成扱いにしてはならない。
6. 各明示inventory対象は、table/column/file/payload単位で owner、purpose、collection trigger、policy version、retention、legal hold、処分方式（delete/logical delete/anonymize/restrict/export）、DSAR provider、result evidenceを持たなければならない。未承認の値は推測せず `UNKNOWN` とする。

### PR-R2 read-only dry-run

1. dry-run は no-write であり、業務DB、migration、ファイル、backup、replica、外部providerへ接続しない。
2. dry-run は各要素を少なくとも `CANDIDATE`、`BLOCKED`、`UNKNOWN` のいずれかへ分類し、理由、blocker、確認不足、provider呼出しをしなかった事実を説明する。
3. 次のいずれかを検知した要素は `BLOCKED` とする: active legal hold、未完了の法定保存、immutable audit、active business blocker、scope外provider、未解決の本人同定/同姓同名、既存document archiveとの整合不能。
4. owner、purpose、trigger、retention policy、hold状態、audit状態、scopeが未確認の場合は `UNKNOWN` とし、推測で候補化しない。
5. `CANDIDATE` は削除/匿名化の許可ではなく、「承認済みpolicy、本人/対象scope、期限、blockerなしが入力上成立した場合の候補」に限る。人の承認と二者承認が別途必要である。
6. dry-run入力はraw PIIを含まないredacted snapshotに限定する。ログ・出力には氏名、email、電話、住所、自由記述、token、secret、raw promptを出さない。

### PR-R3 DSAR subject resolution と export境界（撤去済み。PR #695、2026-12-16。番号だけ残す）

> 本節の要件は撤去した本人請求（DSAR）の当時の記録で、今の要件ではない。保存期間・保全の要件（PR-R1・PR-R2・PR-R4・PR-R5）は変えていない。

1. request受付、本人確認、subject resolution、scope確定、検索、第三者redaction、export、delivery、reopen/appealを別状態として管理する。
2. 本人確認が不十分、同姓同名、複数候補、第三者情報混在の場合は、人によるresolution/確認が終わるまで検索結果を確定しない。
3. export は請求者本人のscopeに限定し、第三者の氏名、連絡先、契約相手、他要員、監査actor等をredactする。redaction不能ならexportをfail-closedする。
4. requestのdue date、case owner、decision、reason、delivery、appeal/reopen、承認者と監査証跡を保持する。期限・法的判断は責任者が決定する。
5. scope外の外部providerやAI providerへ、請求の存在またはsubject情報を送信しない。

### PR-R4 処分実装の将来gate

1. F1以降を開始するには、DG-07の承認済みpolicy/owner、legal/HR/tax責任、hold開始/解除権限、二者承認、本人確認、期限、処分方式、provider scopeが文書化されなければならない。
2. B1以降は処分flag既定OFF、approved policy allow-list方式、緊急停止、対象ごとのclaim/idempotency、再送、部分失敗、誤対象取消、backup restore後の再検証を持たなければならない。
3. audit logとlegal document originalは、DSARだけを理由に無条件削除してはならない。処分候補は、既存 `t_document_disposal_request` および監査/復旧証跡との整合を確認してから扱う。
4. システムは「削除してよい」という法的結論を生成しない。人が承認したpolicyとcase decisionを実行条件として受け取るだけとする。

### PR-R5 承認証跡とReview境界

1. approved scope、Privacy owner、Decision Gate、Base branch/SHAは、実在する承認記録への参照なしに確定してはならない。placeholderや口頭説明は承認証跡として扱わない。
2. 承認値が未提供の場合、technical comparison base（このincrementでは `origin/main@f131f51c50dbfb68ffc8e71878da52947560c80e`）とmerge-baseを別項目で記録し、approved Baseとの差を未解決としてfail-closedにする。
3. PLAN FAILまたはPLAN CONDITIONALの間は、F1-M、外部I/O、処分flag、PRを開始しない。独立ReviewのPLAN/IMPLEMENTATION双方PASS後だけ、Review側が次の手続きを判断する。
4. 開発側のgate validatorは、承認証跡・各外部gate・mechanical coverage・専用worktree/remote boundaryの欠落を `HARD_STOP` として再現可能に報告しなければならない。validatorは承認、法的判断、独立Review verdict、F1-M/本番処分の許可を生成してはならない。
5. `APPROVED_DEV_ONLY` はDEV-0/D0 scopeのPLAN authorizationだけを表す。Full Feature PLAN、Production PLAN、法的承認、正式Privacy Owner確定、PR/release許可を表さない。

## 3. 受入基準（今回）

- [ ] `<APPROVED_SCOPE>`、`<OWNER>`、`<BASE_COMMIT>`、`<BASE_BRANCH>` の実値が承認記録に置換されている。
- [ ] DG-07、外部専門家、社内責任者 gate がPASSになっている。
- [ ] inventoryにDB table/column、file/object、AI payload、owner/purpose/trigger/retention/hold/disposition/provider/evidenceが載り、全migration/entity/providerのcoverage hash・生成証跡が揃っている。現状は明示row未整備の対象が残るためUNKNOWN/BLOCKED。
- [x] 機械的coverage scannerを追加し、未マップ対象が候補化されず、coverage不完全時に非0終了することを確認した。
- [x] dry-runがno-writeでcandidate/blocked/unknownを説明し、fixtureでhold、audit、同姓同名、scope外、unknownを扱う。
- [x] 通常checkoutを変更せず、専用worktree/branchで作業した。
- [ ] F1以降のDDL、provider、dashboard、DSAR export、処分batch、restore/evidenceはgate完了後の別incrementとする。
