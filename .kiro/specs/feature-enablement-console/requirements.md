# 機能の開放を system 内で行う（管理者 1 名が条件を確かめて画面から開く）要件

> **読み方（2026-12-17）**: 画面「機能の開放」は PR #695 で撤去した（2026-12-16。V223）。追加の機能は `production-launch/feature-switches.md` の機能スイッチ（既定 ON）で開閉する。本書は当時の記録で、節番号は code と試験が参照するため変えない。 本書が参照する `jp-pint-digital-invoice`・`data-migration-import-center`・`customer-success-service-desk`・`integration-hub-public-api` の仕様書フォルダは、機能の撤去（PR #695、2026-12-16）に伴い `.kiro/specs/` から削除した。本書のそれらに関する記述は当時の記録で、今の仕様ではない。

> **読み方（2026-12-17。#696・#701）**: 本書は当時の計画・記録であり、本文は変えていない。本文の「privacy-admin 2名以上」「hold の解除・policy の有効化は別人でなければならない（職務分離・SoD）」と読める記述は今の仕様ではない。2026-12-17 の利用者決定で privacy-admin は1名で運用でき、業務の中の二人の確認（hold の解除の要求者・発行者・承認者と開始者との分離、保存期間の規則の登録者と有効化者、envelope の申請者と承認者）は既定では求めない（設定 `PRIVACY_TWO_PERSON_RULE_ENABLED`、既定 `false`。`true` で従来の別人が必要な規則に戻る）。本人請求（DSAR）の二人の確認は変えていない。

- 状態: **実装済み（ENT-FE-C1〜C4。staging の Demo と FE-E04 は人が行う。未取得）**。2026-11-30 に、今の動きだけを書く文書へ書き直した。以前の版（申請・二人の承認・署名の登録・組・失効）は、git の履歴（`90f60593` まで）にある。
- 設計は `design.md`、実装の手順と記録は `tasks.md`。
- 関連する正本: `.kiro/specs/production-launch/feature-switches.md`（以下「FS」）、`.kiro/specs/production-launch/deploy-runbook.md`（以下「RB」）、`ops/backup/runbooks/restore-cutover.md`、`ops/security/runbooks/integration-hub-public-api.md`、`.kiro/specs/data-migration-import-center/a1a-ingress-operations.md`、`.kiro/specs/privacy-retention-dsar/production-bridge-phased-plan.md`。
- 要件の番号（`FE-RQ-nnn`・`FE-AC-nnn-nn`）と節の番号は、code の Javadoc と試験が参照するため変えない。廃止したものは「廃止」と書いて番号だけを残す。

## 1. 背景

- 以前の機能スイッチは配備の設定（環境変数）で決まり、切替えに再起動が要り、prod の起動時検査が条件の足りない機能のために app 全体の起動を止めていた。開閉を system の中へ移し、条件の足りない機能だけを閉じるようにした（段階 A〜E。2026-11-23〜25）。
- 2026-11-22 の決定では、開くのに署名（PDF）の登録と、申請者と別の管理者の承認を求めていた。製品を納める相手（1 社の企業）の管理者は開発の文書・署名者を持たず、求めた署名の多くは開発の側の受理だったため、2026-11-29 に利用者が、管理者 1 名が画面で確かめて開く形へ変えた（§2 の D-11〜D-14）。

## 2. 利用者の決定（2026-11-22。本書はこれに従う）

2026-11-29 の決定（**本節の他の決定と §3 以降に優先する**。製品は 1 社の企業に納め、企業の管理者は開発の文書を持たない。§3 以降は、この決定に合わせて ENT-FE-C4（2026-11-30）で書き直した。以前の版は git の履歴にある）:

- **D-11 開くのは管理者 1 名**: 機能を開くのは企業の管理者 1 名とする。画面で「何ができるようになるか・影響・条件の検査の結果・関係する設定の値」を確かめ、理由（必須、500 字以内。個人情報を書かない）と確認の印を付けて実行する。誤操作は、状態の版（`expectedVersion`）と確かめた内容の指紋（`operationFingerprint`。単位・状態の版・親の状態・関係する設定・条件の code と成否の SHA-256）を、世代の行を lock した後に読み直した状態と照合して防ぐ（違えば 409 で、最新の内容を見直させる）。閉じる操作にも `expectedVersion` を要する。NF07 の 2 単位を開閉できるのは privacy-admin に所属する管理者だけ（権限であって 2 人目ではない）。自動の条件の検査、操作の記録（監査・履歴・全管理者への通知）、緊急の総スイッチ、親子、NF05 の次の再起動での反映、条件が外れた時の自動閉鎖は残す。業務の中の二人の確認（hold の解除、DSAR の承認、NF01 の二者確認、管理者の変更）と NF08 の閉鎖は変えない。
- **D-12 署名・申請・承認・失効を廃止**: 機能を開くための署名（PDF）の登録と確認、申請と承認、署名の失効による自動閉鎖を無くす。段階: ENT-FE-C1 で申請・承認と、NF01・NF01 二者確認・NF02・NF02 顧客ポータル・NF03・NF03 資格番号・NF04・NF10 の署名の条件を外した。ENT-FE-C2 で NF06・NF05 の署名の条件を外した（NF06 は取込元の許可の名単を設定に、NF05 は開いた時に残す配備の設定の指紋に置き換えた）。ENT-FE-C3 で NF07 の 2 単位の署名・決定の束縛（D-01・D-06・D-09）・副入口の署名（D-02・D-03・D-05 と証拠の類）と、決定の期間の監視を外した（技術の条件だけで開閉し、期日の経過では閉じない）。**署名の基盤（表・trigger・API・画面・file の種別・消去の job・文言）は ENT-FE-C4 で撤去した（V211）**。**業務の中の二人の確認は 1 つも変えていない**（hold の解除の発行者・承認者の 2 つの claim、保存期間の規則の登録者≠有効化者、本人請求の準備者≠承認者、開示 package の作成者≠承認者、NF01 の二者確認。DB の CHECK も同じ）。hold の解除で発行者・承認者を開始者と別の人にする規則（`privacy.hold.release.starter-separation`）は、署名を無くした後に配備の設定だけで緩められないよう、**prod では常に求める**（緩める値は使わず、起動の時に WARN。dev・test は設定のまま）。開始者の分からない hold の扱い（`unknown-starter`）は配備の設定のまま残し、認める設定なら起動の WARN と保持・保全を開く確認画面に出す（ENT-FE-C3b）。
- **D-13 画面は業務の言葉**: 画面と通知は業務の言葉だけを 4 言語で出す（通知は日本語）。機能の key・条件の code・理由の code・設定の key・環境変数・開発の文書名を出さない。条件が足りない時は「何が足りないか」と「誰が何をすればよいか」を出す（区分は `FeatureConditionGuide`）。log の `errorCode=` の code は変えない。
- **D-14 設定の変更も 1 名**: 画面で変える設定（NF02 の公開範囲 `visible-since` と、NF06 の取り込みを許す元のシステム `nf06.import-admission.source-codes`。NF07 の `nf07.dsar.due-days`・`nf07.dsar.package-max-age`・`nf07.dsar.identity-rule-ref` は privacy-admin の管理者 1 名。ENT-FE-C3）は管理者 1 名が、変更前と変更後の値を確かめ、理由（必須、500 字以内。個人情報を書かない）と確認の印を付けて変える。NF06 の名単は 1〜50 件で、NF06 が開いている間は空にできない（閉じている間は未設定に戻せる）。範囲を広げる変更はより目立つ警告を出す。`expectedVersion` を照合し、変更前・変更後の値と理由を監査・履歴・全管理者への通知に残す。
  - **NF07 の設定（ENT-FE-C3）**: 請求への回答の日数（1〜366 日）・開示する資料を保存する期間（1 時間〜366 日。1 時間単位）・本人確認の手順書の名称と版（4〜64 文字の 1 行。NFC にそろえて前後の空白を除くほかは、入力した文のまま記録に残す。見た目に何も出ない文字は拒否。「未定」「TBD」等の埋め草は拒否）。既定の値は無く、1 つでも無い・使えない間は本人請求を開けない（開いていれば定期の評価で閉じる）。本人請求が開いている間は空にできない。日数と期間の変更は新しく受け付ける請求・新しく作る開示 package から効き、決まった期限日・消去の日時は変わらない。手順書を変えると、前の手順書で本人確認を済ませた進行中の請求は、従来どおり 409 で止まる（終了の記録と受付け直し）。
  - **NF07 の値は privacy-admin だけに見せる（ENT-FE-C3。主控の判断）**: privacy-admin でない管理者には、NF07 の設定は名前と設定済みか否かまで、NF07 の履歴と詳細は「いつ・誰が・何をしたか」までを見せ、設定の値・開いた理由・変えた理由・閉じた説明は出さない。全ての管理者に届く通知と監査の本文には、設定の名前と設定済みか否かだけを書く（値と理由の全文は履歴の行）。**理由の監査（`FEATURE_OPENED_REASON`・`FEATURE_CLOSED_REASON`・`FEATURE_SETTING_REASON`）も、NF07 は正文を書かず「理由は履歴の行にある」の印だけ**とし（監査の一覧と CSV は全ての管理者が読めるため。ENT-FE-C3b。C1b の「監査にも全文」の例外）、NF07 の `FEATURE_OPENED` には操作の指紋も書かない（設定の値の SHA-256 から作るため）。他の機能の監査は従来どおり。

2026-11-22 の決定:

- **D-1 開放を system の中に移す**: 開閉は配備の設定から system の中へ移す。各機能は system の中で条件を満たし、二人の承認を経て、個別に開く。go-live（初回リリース）は機能を開いていることを前提にしない（2026-11-22 の「初回リリースは NF08 以外を全て ON」の前提を置き換える）。**go-live の前に実装を終える**。
  - 2026-11-29 の D-11 で変更: 「二人の承認を経て」は「管理者 1 名が確かめて」と読む（二人の承認は D-12 で廃止）。
- **D-2 反映**: 即時に反映できる機能は即時に反映する。**NF05 の inbound・outbound を開ける変更は次の再起動で反映し、閉じる変更は即時に反映する**（既存の kill switch）。
- **D-3 承認**: **申請者と別の管理者 1 名**が承認する（申請者≠承認者。DB でも防ぐ）。各機能が要する署名は system の中に登録する: 署名者の役割・署名日・有効期限・文書の本体と SHA-256。
  - **2026-11-29 の D-12 で廃止**（申請者と承認者の分離、署名の登録）。開くのは管理者 1 名（D-11）。NF07 の署名の条件も ENT-FE-C3 で外した。
- **D-4 条件が後で満たされなくなったとき**: **その機能だけを閉じて警告する**。他の機能と app は動き続ける。条件が戻った後は、管理者が再び開く（同じく二人の承認）。
  - 2026-11-29 の D-11 で変更: 再び開くのも管理者 1 名（「同じく二人の承認」は D-12 で廃止）。
- **D-5 配備の設定**: **鍵（secret）と緊急の総スイッチだけを残す**。総スイッチは既定で許可し、閉じると system の中でも開けず、開いている機能は直ちに閉じる。署名の決定 ID・文書の hash（現在の `*_APPROVAL_*`・`*_DIGEST`・`*_SIGN_OFF_REF`・`*_DECISION_ID` の類）は system の登録へ移し、署名の差替えに再起動を要しない。
  - 2026-11-29 の D-12 で変更: 署名の決定 ID・文書の hash の登録は廃止する（NF07 も ENT-FE-C3 で廃止した）。鍵と総スイッチだけを残すことは変えない。
- **D-6 NF08 は対象外**: code の定数と prod の起動拒否で閉じたままにする。

2026-11-22 の追加の決定（`design.md` §18 の判断点への回答）:

- **D-7（J-01）**: system へ移すのは機能スイッチと署名の値だけとし、基盤の設定（NF05 の topology・承認の内容の一覧、NF07 の Journal の接続・trust 文書の path 等）は配備の設定に残す。その内容は署名の digest で決定に束縛する。
- **D-8（J-09）**: 時間要因は新しい規則に置き換える。署名の失効でその機能を自動閉鎖して警告し、NF06 の期間外は NF06 全体を閉じる（404）。署名日前の署名では開かず、管理者の申請と承認で開く。これは 2026-11-14 の時間要因の規則（失効・署名日前は起動を止めず OFF 扱い、署名日に自動で開く）を置き換える。
  - **2026-11-29 の D-12 で廃止**（署名の失効による自動閉鎖、署名日前の署名、申請と承認。NF07 も ENT-FE-C3 で廃止した）。署名を要しない単位は期限を持たず（`openUntil` は上限なし）、失効では閉じない。
- **D-9（J-16）**: NF02 の全社共通カレンダーは開放の時だけの条件とする。申請・承認の時に当年度の暦を必須にし、その後は継続の条件にせず NF02 を自動閉鎖しない。暦の期限の 30 日前から警告（監査と管理者への通知）し、暦が無い間は現行の WARN `missing_calendar` と土日だけを休日とする計算を続ける。
  - 2026-11-29 の D-12 で変更: 「申請・承認の時」は「開く時」と読む。開放の時だけの条件であること、期限の警告、暦が無い間の計算は変えない。

2026-11-23 の利用者の確認（段階 C の review rb-fe-c の判断点 7）と、2026-11-28 の利用者の確認（hold 開始。独立の再確認の指摘）:

- **D-10（D-4 の例外の確認）**: NF07 保持・保全の副入口 **REL・REG** は D-4 の対象外とし、技術の条件（trust 文書の鮮度・anchor・verifier）が戻れば自動で開く。署名に依る回復（D-03・D-02 等の更新、証拠の類の再登録）は新しい署名の二人の確認を要する（一人で副入口を開き直す経路は無い）。開放単位（保持・保全）の再開は D-4 のとおり二人の承認を要する。FE-RQ-005 の例外と §3 の副入口は REL・REG についてこの確認に従う。
  - 2026-11-29 の D-11 で変更: 開放単位（保持・保全）の再開は privacy-admin の管理者 1 名。副入口の署名の条件は ENT-FE-C3 で外し、技術の条件（Journal の appender の権限・trust 文書の鮮度と構造・anchor・verifier・設定）だけで開閉する。条件の部品が 1 つも無い副入口は開かない。
- **hold 開始（`HOLD_START`）の自動の再開も D-10 に含める（2026-11-28 の利用者の確認。REL・REG に続く 3 つ目の例外）**: hold 開始も同じく DB の状態を持たず、技術の条件（Journal の appender の権限等）が戻れば自動で開く。2026-11-23 の利用者の確認は REL・REG だけで、hold 開始は J-03 の推奨（独立 review で同意、2026-11-22）のままだったため、独立の再確認（2026-11-28）の指摘を受けて利用者に確認し、利用者が「自動の再開を受け入れ、文書に明記する」と決めた（code は変えない）。署名に依る回復（D-05 の更新、`NF07_D05_OWNER_ACCEPTANCE` の再登録）は REL・REG と同じく新しい署名の二人の確認を要する。

## 3. 用語

| 用語 | 定義 |
|---|---|
| 開放単位 | 開く・閉じる操作の単位になる機能。§6 の 13 件。画面では「機能」と呼ぶ。 |
| 副入口 | 開放単位の下で、別の技術の条件で要求ごとに開閉する入口。NF07 保持・保全の hold 開始・hold 解除（REL）・保存期間の規則の登録と有効化（REG）。開く・閉じる操作の単位にはしない。条件が戻れば自動で開く（D-4 の例外。D-10）。 |
| 開放状態 | 開放単位の DB 上の状態（FE-RQ-002）。 |
| 実効値 | 要求の時点で機能を公開してよいか。開放状態・総スイッチ・親・一時の閉鎖（overlay）・実行時の条件から決まる。`FeatureSwitches#isEnabled` の値。 |
| 条件 | 開放単位を開くために満たす事項。自動検査・鍵（配備の設定にあること）・画面の設定・親・総スイッチ。既定は継続の条件（開いている間も評価し、外れたら自動閉鎖）。 |
| 開放の時だけの条件 | 開く時だけ判定し、開いた後に外れても閉じず警告だけをする条件。NF02 の全社共通カレンダーだけ（D-9）。 |
| 開放の遷移の前提 | 開く操作と、NF05 の `OPEN_PENDING_RESTART` を最初に反映する起動の時だけ判定する技術上の前提。NF05 outbound の送信の停止の記録（`barrier.offRecorded`）だけ。 |
| 画面の設定 | 管理者が画面「機能の開放」の「設定」で変える値（5 件。FE-RQ-010）。 |
| 接続の内容の指紋 | NF05 を開いた時に確認画面で確かめた接続の内容（秘密でない値）の SHA-256 と正規形の版。開放状態の行に残し、配備の設定と照合する（FE-RQ-008）。 |
| 操作の指紋 | 確認画面で確かめた内容（単位・状態の版・親の状態・関係する設定・条件の code と成否・NF05 は接続の内容の指紋）の SHA-256。実行の時に照合する（FE-RQ-003）。 |
| 総スイッチ | 配備の設定の `FEATURE_ENABLEMENT_ALLOWED`（FE-RQ-007）。 |
| 自動閉鎖 | 条件の不成立・総スイッチで system が開放状態を閉じること。再び開くには管理者の操作が要る。 |
| 一時の閉鎖（overlay） | DB の状態を変えずに実効値だけを閉じること。評価器の例外・snapshot の古さ等で使い、原因が消えれば戻る。 |
| 再起動待ち | NF05 を開いた後、次の起動までの状態（`OPEN_PENDING_RESTART`）。 |
| snapshot・世代 | 開放状態・設定を memory に読み込んだものと、tenant ごとの変更の通し番号。filter の hot path は snapshot だけを読み、他の instance は世代の変化で読み直す。 |
| 番号 | 画面の「システムの管理担当に伝える番号」。要求の correlation id で、log `FEATURE_ENABLEMENT_CONDITION` の `reference=` と同じ値。 |

## 4. スコープ

対象: 13 の開放単位の開閉を DB の状態で行う判定層、管理者 1 名の開く・閉じる・設定の変更、自動閉鎖、条件の評価器と起動時・定期の評価、管理者専用の画面と API、総スイッチと旧い変数の拒否、NF05 の次の起動での反映、NF07 の実行時の開閉。

対象外: NF08（D-6。`AiProductionSafetyValidator` と `PERMIT_ONLY_DISPATCH_WIRED=false` は変えない。NF08 の承認・署名は D-12 の対象ではない）。機能の開放と関係しない prod の起動時検査（§7 の「残す」）。基盤の設定（DB・OIDC・NF05 の topology と接続の内容・NF07 の Journal の接続・trust 文書の path 等）を DB へ移すこと（D-7）。多 tenant での公開（SRE-1）。複数 instance での運用（SRE-5。仕組みは複数 instance でも安全側に倒れるようにする）。企業が決める値・企業が開く前に行う確認そのもの（RB §1.7 B・§8 に素材を書く。system は検査しない）。

**業務の中の二人の確認は対象外で、1 つも変えない**: hold の解除の発行者と承認者、保存期間の規則の登録者と有効化者、本人請求の準備者と承認者・開示 package の作成者と承認者、NF01 の二者確認の提出者と確認者、文書の廃棄の申請者と承認者、break-glass の承認。

## 5. 要件と受入基準

### FE-RQ-001: 開放単位と条件の目録

- 開放単位は §6 の 13 件とする。NF08 は含めない。
- 開放単位ごとに、鍵・親・開放の時だけの条件・開放の遷移の前提・固有の評価器の要否・再起動の要否・個人情報の機能か・副入口を、目録（`FeatureEnablementCatalog`）として code に持つ。署名の種別は持たない（廃止）。
- 条件の code ごとに「評価できない類」（照会・接続の失敗。`*.unverifiable`、`journal.unreachable`、`evaluator.*` 等）かどうかを目録に持ち、`UNVERIFIABLE` として扱う。
- 子の開放単位（NF01 二者確認・NF02 顧客ポータルの問い合わせ・NF03 資格番号）は親が開いていることを条件に持つ。NF05 の inbound と outbound、NF07 保持・保全と DSAR は親子にしない。
- 固有の評価器を要する開放単位に評価器が登録されていなければ、条件 `evaluator.missing` で開けない（fail-closed）。
- 条件の code ごとに、画面に出す区分（`FeatureConditionGuide`。「何が足りないか」「誰が何をすればよいか」「直す画面」）を持つ。画面に code を出さない（D-13）。

受入基準:

- **FE-AC-001-01** WHEN `Feature` の全ての値を走査する THEN 各開放単位に目録の行があり、NF08 の行は無い（`FeatureEnablementCatalogCoverageTest`）。
- **FE-AC-001-02** WHEN 評価器を登録しない開放単位を開く THEN 409 で拒否され、開放状態の行は増えない。
- **FE-AC-001-03** WHEN 画面の一覧を開く THEN 13 件が表示され、各件の条件の要約が業務の言葉で出る。WHEN main の条件の code を走査する THEN 全てが区分を持つ（`FeatureConditionGuideTest`）。

### FE-RQ-002: 開放状態と遷移

- 開放状態は `CLOSED`（未開放。行が無い）・`OPEN`・`OPEN_PENDING_RESTART`（NF05 だけ）・`AUTO_CLOSED`（理由の code を持つ）・`MANUALLY_CLOSED` とする。
- 遷移は次だけを許す（他は 409）: 開く（`CLOSED`・`AUTO_CLOSED`・`MANUALLY_CLOSED` → `OPEN`、NF05 は `OPEN_PENDING_RESTART`）、閉じる（`OPEN`・`OPEN_PENDING_RESTART` → `MANUALLY_CLOSED`）、自動閉鎖（同 → `AUTO_CLOSED`）、再起動での反映（`OPEN_PENDING_RESTART` → `OPEN` か `AUTO_CLOSED`）。
- 親の開放単位が閉じたら、開いている子は同じ transaction で `AUTO_CLOSED`（`PARENT_CLOSED`）にする。子を再び開くには管理者の操作が要る。
- 申請・承認・却下・取下げ・期限切れ・陳腐化は**廃止**（D-12。表も V211 で撤去）。

受入基準:

- **FE-AC-002-01** WHEN 許さない遷移（例: `OPEN` を開く、`CLOSED` を閉じる）を要求する THEN 409 になり、状態・履歴の行は変わらない。
- **FE-AC-002-02** WHEN 親を閉じる THEN 開いていた子は同じ transaction で `AUTO_CLOSED`（`PARENT_CLOSED`）になり、親を開き直しても子は閉じたままである。
- **FE-AC-002-03** 廃止（申請の期限切れ）。

### FE-RQ-003: 開く操作（管理者 1 名）

- 開く操作は「内容の確認（`open-preview`）→ 理由と確認の印 → 実行（`open`）」で、管理者 1 名が行う。確認画面には、機能の説明と影響、条件の検査の結果、関係する設定の値、NF05 は接続の内容、NF07 は今の状態（個人情報の管理者の人数と必要な人数・有効な保存期間の規則の件数・開始者の分からない hold の解除を認める設定か・副入口の状態）を出す。
- 実行は、状態の版（`expectedVersion`）・操作の指紋（`operationFingerprint`）・理由（必須。500 文字以内。使えない文字は 400）・確認の印（`acknowledged`）を要する。NF05 は「この内容で開く」の印（`configurationAcknowledged`）も要する。
- 実行の順序: 行為者と総スイッチ → 外部への検査（lock の前）→ 世代の行の X lock → 読直し → 状態 → 条件の評価（開く遷移の前提を含む）→ 版と操作の指紋の照合 → 条件の成否 → 開放状態の行 → 履歴 `OPENED`（NF05 は `OPENED_CONFIGURATION` も）→ 監査 `FEATURE_OPENED` → commit の後に全ての管理者へ通知。版・指紋の不一致は 409 `CONTENT_CHANGED`、条件の不成立は 409 `CONDITIONS_UNSATISFIED` を結果の値で返し、状態を変えない。
- 行為者は、その時点で有効な管理者（role `管理者`、`status=1`、未削除、lock 中でない、設定の tenant）で、session は prod では IdP が MFA を保証した OIDC の session とする。break-glass・bootstrap・local の form login の session は拒否する（`design.md` §11.2）。NF07 の開放単位を開く・閉じる操作と NF07 の設定は、privacy-admin に所属する有効な管理者だけ（`design.md` §11.3）。
- **二人目の承認は求めない**（D-11）。申請者と承認者の分離・未決の申請・指紋の陳腐化は**廃止**。
- 総スイッチが閉じている間・property の源の間は、開く操作と設定の変更を 409 で拒否する。
- 条件・状態のために開けなかった時（409）は、成り立たない条件・状態の code を INFO log `FEATURE_ENABLEMENT_CONDITION` に 1 行残し、画面に番号を出す。入力の誤り（400）と権限の不足（403）には残さず、番号も出さない。
- 管理者の role を新しく得た利用者（作成・role 変更・再有効化）がいれば、有効な管理者全員へ通知する（RB §5.6）。

受入基準:

- **FE-AC-003-01** 廃止（自己承認の拒否）。**FE-AC-003-02** 廃止（未決の申請の一意）。
- **FE-AC-003-03** WHEN break-glass の session、bootstrap の session、lock 中・無効・削除済みの管理者、管理者以外の role が開く・閉じる・設定を変える THEN 403 になる。
- **FE-AC-003-04** WHEN 内容の確認の後に条件・設定・状態が変わってから実行する THEN 409 になり、開放状態は変わらず、画面は最新の内容を見せ直す。
- **FE-AC-003-05** WHEN privacy-admin に所属しない管理者が NF07 の開放単位を開く・閉じる、NF07 の設定を変える THEN 403 になる。
- **FE-AC-003-06** WHEN 同じ内容を確かめた 2 人が同時に開く THEN 1 件だけが成功し、もう 1 人は 409 になる。WHEN 開く操作と古い判定の自動閉鎖・閉鎖・設定の変更が並行する THEN 世代の行で直列になり、deadlock も lock 待ちの timeout も起きない（MySQL の並行の試験）。
- **FE-AC-003-07** 廃止（`STALE`）。

### FE-RQ-004: 署名の登録と確認（廃止）

2026-11-29 の D-12 で廃止した。署名・組・延長・差替え・失効・文書の保存・専用の取得・消去の job（D17）・登録されなかった文書の削除（D18）は、ENT-FE-C4 で表・trigger・code・画面・文言ごと撤去した（V211。FE-AC-004-01〜09 は全て廃止）。

撤去の後も守ること:

- 以前の試しの DB に `t_file_security_metadata.file_kind = 'FEATURE_SIGN_OFF'` の行が残っていても、汎用の取得（`load`）と再検査（`rescan`）は種別の名前で拒み（403）、孤児の清掃は有効な行のある実体を飛ばす。どちらも例外で止まらない（`FileStorageServiceImplTest`・`RetiredFileKindCleanupH2Test`）。
- NF07 の開示 package（`PRIVACY_EXPORT`）の 5 つの登録・D10・孤児の清掃は変えない。server が作る種別の判定は `FileKind#isServerGeneratedOnly` だけで行い、撤去した種別を除く全ての種別で以前の判定と等価である（試験で固定）。

### FE-RQ-005: 条件の継続評価と自動閉鎖

- 条件は次の時に評価する: 起動時（port を開く前に、開いている開放単位の全てを）、定期（既定 5 分ごと。加えて JST 0:00 の直後の日の始まり）、開く操作・内容の確認、画面の「再評価」（表示だけ。状態を変えない）。
- 定期の評価は `@Scheduled` と `@SchedulerLock` で行い、method は `void` を返す。scheduler が無効（`app.scheduling.enabled=false`）の間は動かない。
- 条件が成り立たない（`UNSATISFIED`）と分かったら、その開放単位だけを直ちに実効値で閉じ、`AUTO_CLOSED`（理由の code）に遷移し、`recordDomainEventRequired` で監査し、管理者へ通知し、WARN log（`errorCode=FEATURE_AUTO_CLOSED`）と metric を出す。他の開放単位と app は動き続ける（D-4）。
- 評価できない（`UNVERIFIABLE`）時は、直ちに一時の閉鎖で実効値を閉じ、`unverifiable_since` に書いて全ての instance が同じに閉じる（DB に書けない時はその instance の memory でだけ閉じる）。評価の間隔の 3 倍続いたら `AUTO_CLOSED`（`EVALUATION_UNVERIFIABLE`）にする。
- 自動閉鎖を DB に書けない時は、その開放単位を「自動閉鎖の書込み待ち」の一時の閉鎖にし、書けるまで閉じたままにする（条件が戻っても、操作なしに開かない）。WARN `errorCode=FEATURE_AUTO_CLOSE_PENDING`。書込み待ちは instance の memory にあり、再起動で失われるため、この WARN の間は再起動しない運用にする（RB §5.5.1）。
- NF05 の、起動の後に別の接続の内容で開き直された process は、判定を他の process に任せ、共有の開放状態を変えない。評価のたびに WARN `errorCode=FEATURE_JUDGED_ELSEWHERE` を出す。
- **機能の条件では app の起動を止めない**（§7）。
- 自動閉鎖の後に条件が戻っても自動では開かない（D-4）。例外は副入口 3 件（D-10）。
- 開放の時だけの条件（NF02 の全社共通カレンダー）は、開いた後に外れても閉じない。暦の有効期間の終わりの既定 30 日前（`/system-config` の `feature-enablement.expiry-warning-days`）から、切れた後も毎日 1 回、監査・管理者への通知・WARN で警告する。
- 署名の失効・取消し・差替えによる自動閉鎖は**廃止**。

受入基準:

- **FE-AC-005-01** WHEN 開いている開放単位の自動検査が成り立たなくなる（例: 単一法人でなくなる、Journal の appender 権限が無くなる、NF05 の接続の内容が変わる）THEN 次の定期の評価で、その開放単位だけが `AUTO_CLOSED` になり、他の開放単位の実効値は変わらない。
- **FE-AC-005-02** WHEN prod の起動で、開いている開放単位の条件が成り立たない THEN app は起動し、その開放単位は `AUTO_CLOSED` になり、起動の log と監査に理由の code が残る。
- **FE-AC-005-03** WHEN 評価器が例外を投げる、または Journal に一時的に届かない THEN その開放単位の実効値は直ちに全ての instance で閉じ、開放状態は 3 回の評価の間続くまで `OPEN` のままで、届けば戻る。
- **FE-AC-005-04** WHEN `@SchedulerLock` の method を走査する THEN 本機能の scheduler は `void` を返す（`ScheduledMethodsHaveSchedulerLockTest`・`SchedulerLockProxyInvocationTest`）。
- **FE-AC-005-05** WHEN 開いている NF02 の全社共通カレンダーの有効期間が切れる THEN NF02 と子は開いたままで、期限の 30 日前から毎日の監査と通知があり、SLA は WARN `missing_calendar` を出して土日だけを休日として計算される。WHEN 当日を含む暦が無い時に NF02 を開く THEN 409 になる。
- **FE-AC-005-06** WHEN 自動閉鎖の書込みが backup の静止で失敗した後に条件が戻る THEN 開放単位は閉じたままで、静止の解除の後に `AUTO_CLOSED` が書かれる。

### FE-RQ-006: 実効値の判定と反映

- `FeatureSwitches#isEnabled` の値（実効値）は、prod では DB の開放状態から作る snapshot で決める: 総スイッチが許可、開放状態が `OPEN`、親の実効値が開、一時の閉鎖が無い、実行時の条件（`FeatureRuntimeCondition`。NF05 の起動時の値等）が成り立つ、の全てが成り立つ時だけ開。期限は持たない（署名の失効日による期限は廃止）。
- filter・ControllerAdvice・scheduler・service 層の gate は `FeatureSwitches` を呼ぶ。hot path は memory の snapshot を読むだけで、DB に往復しない。
- 反映の速さ: 変更した instance では commit の後（同じ要求の応答の前）に snapshot を作り直す。他の instance は世代を既定 5 秒ごとに読み、変わっていれば作り直す。最後に読めた時刻から既定 60 秒を超えたら、全ての開放単位を一時の閉鎖にする（fail-closed）。
- 起動時の最初の snapshot は、`FeatureSwitches` と起動時検査が読む前に読み込む（読めなければ全て閉で、WARN を出す）。
- 画面と API は DB の状態に加えて、実効値と閉じている理由を返す。
- 既存の OFF の時の挙動（filter の 404 の本文・header、menu の非表示、scheduler の no-op、子の gate の 400）は変えない。

受入基準:

- **FE-AC-006-01** WHEN 開く・閉じる操作の応答が返る THEN 同じ instance の次の要求は新しい実効値で判定される。
- **FE-AC-006-02** WHEN filter の hot path を 10,000 回呼ぶ THEN DB の照会は 0 回である。
- **FE-AC-006-03** WHEN snapshot の再読込が 60 秒を超えて失敗する THEN 全ての開放単位の実効値が閉じ、metric `ses_feature_enablement_snapshot_age_seconds` が閾値を超え、再読込が成功すると DB の状態どおりに戻る。
- **FE-AC-006-04** WHEN 開放単位が閉じている THEN `FeatureSwitchFilterTest`・`FeatureSwitchMenuAndViewTest`・`FeatureSwitchSchedulerGateTest` の期待どおりの応答になる。

### FE-RQ-007: 緊急の総スイッチと旧い設定

- 配備の設定に総スイッチ `FEATURE_ENABLEMENT_ALLOWED`（property `app.feature-enablement.allowed`、既定 `true`）を置く。値は原文の `true` / `false` だけで、それ以外は起動を止める。prod は、環境変数・process の環境変数・実効値・束縛済みの値の 4 つが 1 つでも食い違えば起動を止める。
- `false` で起動すると: 最初の要求から全ての開放単位の実効値を閉じる（NF05 は起動時の値も閉じる）。開いている開放単位と再起動待ちを `AUTO_CLOSED`（`MASTER_SWITCH_CLOSED`）にし、監査し、ERROR log（`errorCode=FEATURE_ENABLEMENT_MASTER_CLOSED`）と gauge を出す。開く操作と設定の変更を 409 で拒否する（閲覧と閉じる操作はできる）。
- 閉鎖が DB に書かれていれば、`true` に戻して再起動しても自動では開かない。管理者が 1 件ずつ開き直す（J-11）。閉鎖を DB に書けなかった開放単位（書込み待ち）は DB の行が `OPEN` のままで、その間に `true` に戻すと、誰の操作も無しに開く。戻す前の確認は `restore-cutover.md` §4.7 の 3。
- 配備の設定から次を廃止する（D-5）: 機能スイッチの変数と、画面の設定へ移したか廃止した値（`FeatureEnablementProductionValidator`。前者は目録の開放単位ごとの変数、後者は `LEGACY_SETTING_RULES`。名簿は減らさない）。prod で 1 つでもあれば、値に依らず起動を止める（変数名だけを出し、値は出さない）。`validate-task-definition.ps1` も両 phase で FAIL にする。
- dev・test の profile は、従来の property を開放状態の源として残す（FE-RQ-016）。

受入基準:

- **FE-AC-007-01** WHEN prod で `FEATURE_ENABLEMENT_ALLOWED=false` で起動する THEN 開いていた開放単位は全て実効値が閉じ、`AUTO_CLOSED`（`MASTER_SWITCH_CLOSED`）になり、開く操作と設定の変更は 409、閉じる操作はできる。
- **FE-AC-007-02** WHEN prod で旧い変数（例: `FEATURE_NF02_ENABLED`、`PRIVACY_APPROVAL_D01_DECISION_ID`、`PRIVACY_DSAR_IDENTITY_RULE_REF`、`INTEGRATION_HUB_PUBLICAPI_ENABLED`）が 1 つでもある THEN 起動が止まり、message に変数名だけが出る。
- **FE-AC-007-03** WHEN `validate-task-definition.ps1` で旧い変数を含む task definition を照合する THEN `-Phase Initial`・`-Phase Steady` のどちらでも FAIL になり、`FEATURE_ENABLEMENT_ALLOWED` を secret store に置いても FAIL になる。
- **FE-AC-007-04** WHEN prod で、総スイッチの 4 つの値が 1 つでも食い違う THEN 起動が止まり、message に設定の名前だけが出て値は出ない。

### FE-RQ-008: NF05 は次の起動で開き、閉じるのは即時

- NF05 の inbound・outbound を開く操作は `OPEN_PENDING_RESTART` にし、画面に「次の再起動で使えるようになります」と出す。
- **接続の内容の確認と指紋（ENT-FE-C2・C2b）**: 確認画面に接続の内容（許可する送信元・信頼する中継・受信を許す相手・送信先・証明書の保管庫の種類と SHA-256・送る量と間隔等。鍵・password・path は出さない）を出し、「この内容で開く」の印を要する。条件・内容・指紋は、truststore を 1 度だけ読んだ同じ読取りから作る（作れなければ条件 `configuration.unavailable` で開けない）。指紋（SHA-256 と正規形の版）を開放状態の行に残し、内容を履歴 `OPENED_CONFIGURATION` に残す。開いている NF05 の行に指紋の値と版の両方が無いことは、DB の CHECK（`ck_fe_state_fingerprint`。V211）が拒む。
- 照合は 3 か所で行う: 起動の前の読取り（Spring の bean を作る前。`IntegrationHubEnablementBootResolver`）、起動の境界の検査、定期の評価。違えば `AUTO_CLOSED`（`nf05.<方向>.configFingerprint.mismatch`・`.missing`）。truststore を読めないだけなら状態を変えず、その起動・その評価の間だけ閉じる（履歴 `BOOT_UNVERIFIABLE`）。
- 起動の後、`OPEN_PENDING_RESTART` を、評価が成り立てば `OPEN`（`RESTART_APPLIED`）、成り立たなければ `AUTO_CLOSED` にして監査する。書けなければその起動は閉じたままにし、`AUTO_CLOSED(NF05_RESTART_NOT_APPLIED)` を後で書く。DB を読めなければ NF05 は閉じたまま起動し、状態は変えない。
- 起動の後に別の接続の内容で開き直された process は、自分の実効値だけを閉じ（`nf05.boot.superseded`）、共有の開放状態を変えない。
- 閉じる変更（手動・自動・総スイッチ）は即時に反映する。outbound を閉じる transaction は、barrier の行を `v1|OFF|0|<指紋>` に書き直し `NF05_OUTBOUND_OFF` を監査する。
- NF05 outbound の閉鎖を 2 種類に分ける: **(i) 一時の閉鎖**（開放状態は `OPEN` のまま。評価できない状態か snapshot の古さ）: producer は outbox への書込みを続け、worker は claim を止めるだけで、解ければ同じ process で送信を再開する。**(ii) 確定の閉鎖**（`AUTO_CLOSED`・手動・総スイッチ・書込み待ち）: producer は積まず、処理中は DLQ `KILL_SWITCH`、未送信は barrier の定期の処理が DLQ `STARTUP_REVALIDATION_REQUIRED` にし、保存期間で purge する。
- inbound は、実効値が閉じている間は 404。
- NF05 の保存期間の purge は、NF05 を閉じた後の起動でも動かす。
- outbound の barrier の条件を 2 つに分ける: (a) 継続の条件: barrier の行の tenant の指紋が `sha256(現在の bound-tenant-id)`。(b) 開放の遷移の前提: 行の phase が `OFF` で `NF05_OUTBOUND_OFF` の監査がある。
- gauge `integration_hub_outbound_ready` は、実際に送れるか（隔離の完了・稼働・実行時の開閉）を出す。
- 法人の未解決は、app の起動を止めず NF05 の両方向を自動閉鎖する（`LEGAL_ENTITY_UNRESOLVED`）。判定は port を開く前に行う。
- DG-05 の決定 ID・承認 digest・署名は**廃止**。

受入基準:

- **FE-AC-008-01** WHEN NF05 outbound を開く THEN 状態は `OPEN_PENDING_RESTART` で、再起動の前は worker・scheduler・producer が作られない。
- **FE-AC-008-02** WHEN 再起動する THEN 条件が成り立てば outbound の bean が作られ、barrier が隔離から READY へ進み、状態が `OPEN`（`RESTART_APPLIED`）になる。続く定期の評価の後も、もう一度再起動しても `OPEN` のままで、隔離は走らない。条件が成り立たなければ app は起動し、outbound の bean は作られず、状態は `AUTO_CLOSED` になる。
- **FE-AC-008-03** WHEN 開いている outbound を確定の閉鎖で閉じる THEN 次の worker の tick から送信せず、未送信は DLQ `STARTUP_REVALIDATION_REQUIRED` になり、barrier の行は `v1|OFF|0|<指紋>` になり、開き直しは再起動と隔離を経る。
- **FE-AC-008-04** WHEN 開いている inbound を閉じる THEN 次の要求から `/external-api/**` は 404 になる。
- **FE-AC-008-05** WHEN 起動時に DB を読めない THEN NF05 の property は閉の値で、app は起動する。
- **FE-AC-008-06** WHEN 開いていた NF05 が `AUTO_CLOSED` になった後に再起動する THEN 保存期間の purge の scheduler は作られ、保存期間を過ぎた行を消す。
- **FE-AC-008-07** WHEN outbound が一時の閉鎖になり、その後に評価が戻る THEN 閉じていた間の変更の配信が戻った後に送られ、処理中だった配信は DLQ にならない。
- **FE-AC-008-08** WHEN 開いた後に送信先・送る量・truststore の中身を変えて再起動する THEN `AUTO_CLOSED`（`…configFingerprint.mismatch`）になる。WHEN 起動の境界の安全網が「truststore を読めない」だけで閉じる THEN 状態は `OPEN` のまま、barrier の行は OFF になり、次の起動は隔離を経る。

### FE-RQ-009: NF07 保持・保全を実行時に開閉できるようにする前提

- NF07 の開閉を読む部品は、開放状態（`FeatureSwitches` か開放状態の snapshot）経由で読む。`getRetention().isEnabled()`・`getDsar().isEnabled()` を呼ぶのは property の源だけ。
- 決定 ID の束縛（`privacy.approval.*`）・署名の組・決定の期間の監視は**廃止**（ENT-FE-C3）。本人請求の 3 つの値は画面の設定から読む（`PrivacyDsarSettingSource`。prod は snapshot、dev・test は property）。
- `PrivacyJournalStartupVerifier` の結果を 2 つに分ける: (a) hold の効力を確かめる結果（reader・appender のどちらの principal でも可。開閉・再検査の一時の失敗で UNAVAILABLE にならない）。(b) 開放の条件の結果（appender の権限を要する。開く操作と定期の評価で再検査する）。
- `PrivacyTrustStartupValidator` は開閉に関係なく trust 文書の構造を検査し、結果を副入口（REL・REG）の条件に使う。起動は止めない。
- privacy-admin の group・人数・他 group の許可行の検査は、評価器が `PrivacyProductionConfigurationValidator` の同じ method を呼ぶ。管理者の継続性 guard（`AdministratorContinuityGuard`）は、NF07 が開いている間だけ privacy-admin の人数を判定し、判定の前に世代の行を X lock する（開く操作と直列になる。対象に管理者がいない変更は判定も lock もしない）。
- hold の gate・Journal の event の検証（V1 と V2 の混在）・本人請求の記録の形は変えない。

受入基準:

- **FE-AC-009-01** WHEN NF07 保持・保全を開く THEN 操作の直後から入口が開く。
- **FE-AC-009-02** WHEN Journal の principal が reader の権限しか持たない THEN 保持・保全は開けず、開いていれば自動閉鎖する。hold gate は AVAILABLE のままで、処分・purge・孤児の清掃は既存の hold を守ったまま動く。
- **FE-AC-009-03** WHEN `src/main` を走査する THEN NF07 の flag を読むのは property の源だけである（`PrivacyFeatureFlagReadGuardTest`）。
- **FE-AC-009-04** 廃止（D-06 の失効）。
- **FE-AC-009-05** WHEN 開く操作と privacy-admin を減らす操作（権限 group の置換・停止・削除・role の変更・退社の完了・要員の削除）が並行する THEN どちらの順でも「開いているのに 2 名未満」にならず、deadlock も起きない（`PrivacyAdministratorOpenRaceMySqlTest`・`PrivacyContinuityLockOrderMySqlTest`）。

### FE-RQ-010: 画面の設定（管理者 1 名）

- 画面の「設定」で変える値は次の 5 件とする（D-14）: NF02 の公開範囲 `nf02-customer-portal.visible-since`（日時。未設定でよい）、NF06 の取込元の名単 `nf06.import-admission.source-codes`（1〜50 件。`NF06` が開いている間は空にできない）、NF07 の `nf07.dsar.due-days`（1〜366 日）・`nf07.dsar.package-max-age`（1 時間〜366 日）・`nf07.dsar.identity-rule-ref`（4〜64 文字の 1 行）。NF07 の 3 件は privacy-admin だけが変えられ、`NF07_DSAR` が開いている間は未設定に戻せない。
- 変更は「内容の確認（変更前・変更後と、広がる・狭まる・初めての設定・未設定に戻すの別の警告）→ 理由（必須）と確認の印 → 実行」で、版を照合する。手順書の名称は、初めての設定・未設定に戻す変更でも、進行中の請求への影響を警告する。
- 値は snapshot から毎回読む。変更前・変更後の値（名単は増減の全件）と理由を履歴に残す。NF07 の値と理由は、監査・通知・log に書かず、privacy-admin でない管理者には「設定済みか否か」だけを見せる。
- 値の形の検査は、画面の検査・開く条件・業務の読取りが同じ規則を使う（`FeatureEnablementSettingRules`・`PrivacyDsarRules`・`ImportAdmissionPolicy`・`PortalServiceRequestVisibilityPolicy`）。文字の規則は `VisibleText`（理由・名称で共用。`com.ses.common`）。
- 二人の承認、署名「公開範囲の決定」・棚卸しの署名との照合は**廃止**。

受入基準:

- **FE-AC-010-01** WHEN 公開範囲を変える THEN 次の portal の一覧・詳細・返信・CSAT・添付から新しい範囲で判定される。
- **FE-AC-010-02** WHEN 形の合わない値（offset の無い日時・2000〜2100 年の外・51 件の名単・0 日・仮の名称・見えない文字や異体字の選択を含む名称）を入れる THEN 400 になる。WHEN 版が古い THEN 409 になる。
- **FE-AC-010-03** WHEN `com.ses.privacy` の package を走査する THEN `com.ses.featureenablement.service` を参照しない（`PrivacyFeatureEnablementDependencyTest`）。

### FE-RQ-011: 画面「機能の開放」

- 管理者専用の画面 `/feature-enablement` に 3 つの tab を置く: 機能（一覧・詳細・開く・閉じる・再評価）、履歴、設定。画面と通知は業務の言葉だけを 4 言語（通知は日本語）で出し、機能の key・条件と理由の code・設定の key・環境変数・開発の文書名を出さない（D-13）。
- 足りない条件には「何が足りないか」「誰が何をすればよいか」を出し、後者は実在する画面だけを指す（`FeatureConditionScreen`）。画面の無い条件は「システムの管理担当に依頼」と出し、番号を添える。確かめられなかった条件も同じ形で出す。
- 一覧の条件は定期の評価の結果（memory。評価の時刻を出す）を表示し、「再評価」を押した時だけ 1 件をその場で評価する（1 分に 1 回まで。状態を遷移させない）。
- 閉じる操作は、理由の区分の選択（必須）と自由記述の理由（任意）の dialog を要する。一覧に見せた状態と DB の状態が違えば読み直してからやり直す。NF01 二者確認を閉じる時は、二者確認を含む有効な template の件数を警告に出す。
- 履歴は、開いた・閉じた・自動で閉じた・設定を変えた・副入口の開閉・再起動の反映・評価できない状態を、行為者・時刻・理由とともに出す。無くした種類（署名・申請等）の古い行は「以前の記録」と出す。以前の書き方（`before=…;after=…`）の設定の行も読める。NF07 の値と理由は privacy-admin でない管理者には出さない。
- 既存の frontend の規約に従う（`templates/feature-enablement/list.html`、`static/js/modules/feature-enablement.js`）。375px で横にはみ出さない。

受入基準:

- **FE-AC-011-01** WHEN 管理者が画面を開く THEN 13 件と各件の条件が出る。WHEN 管理者以外の role が開く THEN 403 になり、menu に出ない。
- **FE-AC-011-02** WHEN 画面の文字・応答を調べる THEN 内部の key・code、鍵の値が含まれない。
- **FE-AC-011-03** WHEN `MessageBundleConsistencyTest`・`KoZhCnBundleJapaneseResidueTest`・`ComposedMessageKeyCoverageTest`・`StaticAssetLocalityTest` を流す THEN 通る。

### FE-RQ-012: 権限・menu・action

- API root `/api/feature-enablement` を `ActionPermissionResolver.RESOURCE_NAMES` に resource `feature-enablement` として登録し、画面の path を静的な page の対応に登録する。
- migration で menu `feature-enablement` と `t_role_menu` の `管理者` だけの付与を足す。**管理者以外の group に `feature-enablement.*` を seed しない**。
- `AuthorizationServiceImpl.isAdminOnlyAction` の接頭辞 `feature-enablement.` と `SecurityConfig` の `hasRole("管理者")` で、管理者以外を拒否する。
- `BootstrapSessionFilter` の許可一覧には加えない。break-glass の incident の許可 action では `feature-enablement.*` を拒否する。

受入基準:

- **FE-AC-012-01** WHEN 営業・HR・マネージャー（group あり・なし）が `/api/feature-enablement/units` を呼ぶ THEN 403 になる。WHEN 管理者が呼ぶ THEN 200 になる（`ActionPermissionMatrixTest` に allow-list を足さずに通る）。
- **FE-AC-012-02** WHEN break-glass の incident に `feature-enablement.view` を入れて申請する THEN 400 で拒否される。

### FE-RQ-013: 監査と履歴

- 開放状態・設定の全ての遷移を、同じ transaction の `AuditLogService.recordDomainEventRequired` で監査する（`method` は `FEAT_EN`）。監査の失敗は遷移ごと rollback する。監査の本文は ID・開放単位・状態・理由の code だけで、鍵・氏名を含めない。
- 管理者が書いた理由は、履歴の行（`t_feature_enablement_event.reason`。500 字）と監査（`FEATURE_OPENED_REASON`・`FEATURE_CLOSED_REASON`・`FEATURE_SETTING_REASON`。長ければ複数の行）に残す。**NF07 の理由・設定の値・操作の指紋は、監査に書かない**（「理由は履歴の行にある」の印だけ。監査の一覧と CSV は全ての管理者が読めるため）。通知・webhook・log には理由を書かない（通知の本文に設定の変更の理由だけは出すが、NF07 は出さない）。
- 同じ内容（ID・開放単位・遷移・理由の code・世代・時刻。氏名・自由記述・設定の値は含めない）を INFO log `FEATURE_ENABLEMENT_EVENT` にも出し、DB の外に残す（PITR の後の照合）。
- 履歴は追記専用の表に残し、mapper は `AppendOnlyMapper`、MySQL では BEFORE UPDATE / DELETE の trigger（2 件）で拒否する。
- 自動閉鎖・総スイッチの監査は actor を SYSTEM とする。

受入基準:

- **FE-AC-013-01** WHEN 各遷移を行う THEN 監査と履歴の行が増え、監査の書込みが失敗すれば遷移も rollback する。
- **FE-AC-013-02** WHEN 履歴の行を更新・削除する THEN mapper は例外を投げ（H2）、MySQL では trigger が拒否する。

### FE-RQ-014: 運用と文書

- `infra/ecs/task-definition.prod.json` の雛形に `FEATURE_ENABLEMENT_ALLOWED=true` を置き、旧い変数を置かない。`validate-task-definition.ps1` は旧い変数を両 phase で FAIL にする。
- FS は「system の中で開く手順」、RB §1.7 は「A. go-live の必須前提」と「B. 各機能を開く前の準備（自動の条件・企業が決めて入れる値・企業が確かめること）」、RB §8 は「企業の運用の手順の素材」、`restore-cutover.md` §4.7 は復元の後の手順の正本とする。
- DSAR が閉じた後も受付済みの請求の期限は進むため、閉じている間に未完了の請求があれば privacy-admin へ毎日通知する（件数と最も近い期限日だけ）。

受入基準:

- **FE-AC-014-01** WHEN 雛形を `-Mode Template` で照合する THEN PASS する。WHEN 旧い変数を 1 つ足す THEN FAIL する。
- **FE-AC-014-02** WHEN `DeployRunbookMigrationCountTest` と `ProductionSchemaVersionGuardTest` を流す THEN V211 の件数で通る。

### FE-RQ-015: 非機能

- 性能: filter・ControllerAdvice の判定は memory だけで行う。世代の poll は 1 行の照会を既定 5 秒ごと。定期の評価は既定 5 分ごと（`design.md` §7.3）。
- 単一 instance を前提にするが、複数 instance でも安全側（閉）へ倒れる。自動閉鎖の書込み待ちだけは instance の memory にあり、DB に書けない間は他の instance へ伝わらない（同じ DB に書けないため、他の instance でも開く遷移はできない）。
- **PITR（backup からの復旧）の後**: 開放状態・画面の設定・barrier の行が復旧の時点へ戻る。最初の起動は総スイッチを閉で行い、外部ログと照合し、設定を入れ直し、管理者が 1 件ずつ開き直す（`restore-cutover.md` §4.7）。
- 時刻: JST の業務日で判定する（`Clock` を注入する）。DB の時刻の列は JVM の時計で書く（`AutoFillMetaObjectHandler.rowTimestamp(clock)`）。

### FE-RQ-016: dev・test の profile と既存の試験

- dev・test の profile は、開放状態の源を property のままにする。`app.feature-enablement.source=database` で、dev・test でも DB の源を使える。prod では `database` 以外を起動の時に拒否する。

受入基準:

- **FE-AC-016-01** WHEN 既定の高速 suite を流す THEN 既存の機能スイッチの試験は通る。
- **FE-AC-016-02** WHEN prod で `app.feature-enablement.source=properties` を指定する THEN 起動が止まる。

### FE-RQ-017: 個人データ

- 署名者の氏名・文書・元の file 名は**廃止**（表ごと撤去。FE-AC-017-01・02 は廃止）。data element の catalog の 2 行（`FEATURE_SIGN_OFF_SIGNER_NAME`・`FEATURE_SIGN_OFF_DOCUMENT`）は V211 が消す。ただし、その element の保全（hold）が有効な tenant と、保全の記録の書込みが途中の tenant では残す。
- 残る個人データは、利用者 ID と、管理者が書いた理由・本人確認の手順書の名称（自由記述。個人名・連絡先を書かない案内を画面に出す）だけである（`pii-inventory.md` の DB-153・DB-154・DB-158）。
- 自由記述は、制御文字・書式の文字・対にならない surrogate・私用領域・未割当ての文字を拒み、目に見える文字の無い理由を空として扱う。

## 6. 開放単位の目録

全てに共通: 総スイッチ、（子は）親、鍵。「企業が開く前に確かめること」は RB §1.7 B の表（system は検査しない）。署名の種別（以前の 59 種）と組は**廃止**。

| 節 | 開放単位 | 自動の条件 | 鍵 | 画面の設定 | 反映 |
|---|---|---|---|---|---|
| 6.1 | `NF01` ライフサイクル管理・退社ゲート | なし | — | — | 即時 |
| 6.2 | `NF01_DUAL_CONFIRMATION` 二者確認（親 `NF01`） | 証跡種別が許可値の外の行が 0 件 | — | — | 即時 |
| 6.3 | `NF02` サービスデスク | **開放の時だけ**: 全社共通カレンダーが本日を含む | — | — | 即時 |
| 6.4 | `NF02_CUSTOMER_PORTAL` 顧客ポータルの問い合わせ（親 `NF02`） | 公開範囲の値が日時として正しい（未設定でよい） | — | `nf02-customer-portal.visible-since` | 即時 |
| 6.5 | `NF03` 資格・学習・スキルギャップ | なし（資格番号の暗号鍵は常時の起動時検査） | 常時 | — | 即時 |
| 6.6 | `NF03_CERTIFICATION_PII` 資格番号（親 `NF03`） | なし | 常時 | — | 即時 |
| 6.7 | `NF04` 要員 PWA シェル | なし（`PWA_CONTEXT_SECRET` は常時の起動時検査） | 常時 | — | 即時 |
| 6.8 | `NF05_INBOUND` 公開 API | credential・暗号鍵・専用 DB・送信元と中継と相手の検査、法人の未解決が無い、接続の内容の指紋 | `INTEGRATION_HUB_PUBLIC_ID_KEY`・`INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION`・`INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER` | — | **開くのは次の再起動** |
| 6.9 | `NF05_OUTBOUND` 外部 webhook 送信 | credential・HTTPS・送信先・truststore・送る量の検査、barrier の tenant の指紋、法人の未解決が無い、接続の内容の指紋。**開放の遷移の前提**: `barrier.offRecorded` | 上の 3 つと `INTEGRATION_HUB_TRUSTSTORE_PATH`・`INTEGRATION_HUB_TRUSTSTORE_PASSWORD` | — | **開くのは次の再起動** |
| 6.10 | `NF06` データ移行・取込センター | 取込元の名単、行参照の鍵が使える、`import.metadata.manage` が管理者だけの group にある、単一法人 | `IMPORT_ROW_REFERENCE_HMAC_KEY` | `nf06.import-admission.source-codes` | 即時 |
| 6.11 | `NF07_RETENTION` 保持・保全（privacy-admin） | privacy-admin の group の許可・拒否の形、privacy-admin の有効な OIDC 管理者 2 名以上、他 group に `privacy.` の許可行が無い、Journal の開放の条件の結果（appender） | `PRIVACY_JOURNAL_*` 4 項目 | — | 即時 |
| — | 副入口 `HOLD_START` | Journal に書ける、`privacy.hold.allowed-target-types`・`privacy.clock.max-skew` が有効 | — | — | 要求ごと |
| — | 副入口 `REL`（hold 解除） | trust 文書の構造、発行者と承認者の anchor（異なる authority・主体・鍵）が `ACTIVE`、prod の verifier | — | — | 要求ごと |
| — | 副入口 `REG`（保存期間の規則） | trust 文書の構造、規則の発行者の anchor が `ACTIVE`、prod の verifier | — | — | 要求ごと |
| 6.12 | `NF07_DSAR` 本人請求（privacy-admin） | 画面の設定 3 件、読取り provider が 1 件以上、6.11 の group と人数の条件 | — | `nf07.dsar.due-days`・`nf07.dsar.package-max-age`・`nf07.dsar.identity-rule-ref` | 即時 |
| 6.13 | `NF10` 定期管理レポート | なし（`app.scheduling.enabled=true` でない時は助言だけ） | — | — | 即時 |

`ImportJdbcReconnectGuard`（FS 4.8）は開閉に関係なく起動時に検査し、§7 の「残す」とする。`PRIVACY_DSAR_DEADLINE_WARNING_DAYS`（運用の値）は配備の設定に残す。

## 7. 起動時検査の扱い

**残す（機能の開放と関係しない。prod で満たさなければ起動を止める）**:

- `ProductionSecurityConfigurationValidator` の全て（OIDC・MFA・session・break-glass・管理者の人数・default group・`'*'` を持つ group の `privacy.*` の拒否行）と `ForwardedHeaderProductionValidator`。
- 常時の鍵: `CertificationNumberKeyProviderImpl`、`PwaUserContextService`、`BatchOperationServiceImpl`、`BpCompanyServiceImpl`、compliance の鍵、`AccountingTenantInventoryStartupValidator`（RB §1.0 の 1〜26）。
- `ImportJdbcReconnectGuard`、`BackupQuiesceProductionValidator`、`ProductionSchemaVersionGuard`、`AiProductionSafetyValidator`（NF08）。
- `IntegrationHubProductionEnablementPolicy` の開閉に関係しない部分（`provider.mode` が STUB・LOOPBACK でない、loopback の port が空。outbound が閉じている時の mode は MOCK か HTTPS）、`ExternalApiTomcatConfiguration`、`LegalEntityReadinessStartupValidator` の management copilot の部分。
- 総スイッチの値の解釈と 4 つの値の一致、旧い変数の拒否、prod の源が `database` であること（FE-RQ-007・FE-RQ-016）。

**機能を閉じる（起動を止めず、該当の開放単位・副入口だけを閉じる）**:

| 検査 | 開放単位 |
|---|---|
| `LifecycleDualConfirmationEnablementConditions` | NF01 二者確認 |
| `ImportCenterEnablementConditions`（起動時の `ImportAdmissionStartupValidator`・`ImportRowReferenceKeyStartupValidator` は WARN だけ） | NF06 |
| `PrivacyProductionConfigurationValidator` | NF07 保持・保全、DSAR |
| `PrivacyJournalStartupVerifier` | NF07 保持・保全 |
| `PrivacyTrustStartupValidator` | NF07 の副入口 REL・REG |
| `IntegrationHubExternalApiProperties.validateBoundaries` の開閉に依る部分と `IntegrationHubProductionEnablementPolicy` の credential・inbound・outbound・指紋の検査 | NF05 inbound・outbound（起動の前の評価で閉の値にする） |
| `LegalEntityReadinessStartupValidator` の NF05 の部分 | NF05 inbound・outbound |
| `PortalServiceRequestVisibilityPolicy` の値の解釈（prod は起動時には解釈しない。値は変える時に検査する） | NF02 顧客ポータルの問い合わせ |
