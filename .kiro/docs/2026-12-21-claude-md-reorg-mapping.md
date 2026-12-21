# CLAUDE.md / AGENTS.md 再構成の対照表（2026-12-21）

## 目的

CLAUDE.md は約 72KB（約9000語）まで膨らみ、Claude Code が推奨する上限（1ファイル約200行・約4万字）を大きく超えていた。全文が毎回のセッションで読み込まれるため、規則が埋もれ、古い記述も混ざっていた。AGENTS.md（Antigravity 等が読む）も一部の節を「CLAUDE.md と同文」として二重に持っていた。

## 新しい構成

- `CLAUDE.md` と `AGENTS.md` は**同じ本文**を持つ。違いは冒頭の段落と「Where the details are」の注記・列名だけ。片方を直すときはもう片方も同じに直す。
- 本文の中身: 概要、コマンド、ローカル起動、テストの要点、アーキテクチャの要点、**忘れると壊れる規則の一覧**（各1〜3行、守るテスト名付き）、詳細ファイルの索引、機能モジュールの索引。
- 詳細は `.claude/rules/*.md` に移した。各ファイルは frontmatter の `paths` を持ち、Claude Code は一致するファイルを読む・書く・編集するときに自動で読み込む。Antigravity 等は自動では読まないため、AGENTS.md に「該当領域を編集する前に読むこと」と明記した。
- 規則は**移しただけで削除していない**。削除したのは、下の「直した古い記述」だけ。

## 旧節 → 新しい置き場所

| 旧 CLAUDE.md の節 | 新しい置き場所 |
|---|---|
| Project overview | CLAUDE.md / AGENTS.md「Project overview」（AGENTS.md にあった言語の規則を合流） |
| Commands | 同「Commands」（変更なし） |
| Local database（起動手順・テナント設定・prod の必須設定） | 同「Running locally」 |
| Local database（Flyway の採番・V1 の経緯・repair 手順・dev seed・prod の R__ スクリプト） | `.claude/rules/db-migrations.md`（要点は本文「Rules that break things」） |
| Tests and the DB（H2 スキーマの二つの仕組み） | `.claude/rules/db-migrations.md` |
| Tests and the DB（MySQL イメージの固定・Docker 不要の最終防衛） | `.claude/rules/testing.md` |
| Local vs CI | 要点は本文「Tests」、詳細は `.claude/rules/testing.md` |
| Layering（層の説明・エラー処理） | 本文「Architecture」 |
| Layering（local-cache-scope・mapper-locations・AppendOnlyMapper・SchedulerLock・audit method 長） | 本文「Rules that break things」→ Persistence |
| Security | 本文「Architecture」→ Security（AGENTS.md にあった CSRF の仕組み・要員の動線を合流） |
| User & permission module | `.claude/rules/permissions.md`（API root 追加の3点は本文にも） |
| Engineer ↔ sales-rep & commission module | `.claude/rules/business-modules.md`（ALWAYS の罠は本文にも） |
| Roadmap feature modules: FR 表 | 本文「Feature modules」（Notes 列は各 rules へ） |
| 同: Ingestion-job pattern | `.claude/rules/ai-ingestion.md` |
| 同: ファイル保存の二か所登録・quarantine・server 生成の種別 | `.claude/rules/file-storage.md`（二か所登録は本文にも） |
| 同: 稼働率の口径・定着リスクの一括採点・コンプライアンスの権限 | `.claude/rules/business-modules.md`（要点は本文にも） |
| 同: FR-09 入金消込・freee 会計送信・freee 勤怠同期 | `.claude/rules/freee-accounting.md` |
| S-NF modules | `.claude/rules/privacy-snf.md`（hold gate の規則は本文にも） |
| Capacity and concurrency | `.claude/rules/capacity.md`（ページサイズの規則は本文にも） |
| Internationalization | `.claude/rules/i18n.md`（要点は本文にも） |
| Frontend structure | `.claude/rules/frontend.md`（CDN 禁止・datalist 禁止は本文にも） |
| AI features | `.claude/rules/ai-ingestion.md`（PII と provider の規則は本文にも） |
| Spec-driven task workflow | 本文の同名節（変更なし） |
| AGENTS.md「その他の主要モジュール」 | 本文「Other main modules」（両ファイル共通に） |
| AGENTS.md の「CLAUDE.md と同文」の3節（freee・S-NF・server 生成の種別） | 各 `.claude/rules/*.md` が正本。二重持ちをやめた |

## 直した古い記述

| 旧記述 | 実際 | 対応 |
|---|---|---|
| AI: Gemini と Mock の二択、`@ConditionalOnExpression("!'gemini'.equals(...)")` で fallback を作る | 既定は `rule`。`AiProviderRegistry` が `mock`/`rule`/`gemini`/`openai-compatible` を固定し、未登録値は拒否。各実装は `@ConditionalOnProperty(havingValue=...)`、mock は他の全 provider を除外する式 | `ai-ingestion.md` に現状と provider 追加の手順を記載 |
| 守るテストとして `FeatureEnablementEventMapperImmutabilityTest` | 存在しない（機能開放の画面ごと撤去済み） | 削除 |
| 「Because that smoke test disappears without Docker」 | Docker の有無でテストが消える時代の名残。今は `@Tag("mysql")` で明示的に選ぶ | 書き直し |
| 概要の `(sql/, README.md)` と `sql/001`–`sql/008` | `sql/` には `runbook`/`seed` だけが残り、001〜008 は削除済み | 概要から外し、baseline の説明に「削除済み」と明記 |
| 「All seven list screens」 | `form#searchForm` を持つ一覧は 32 画面 | 「All list screens」に |
| 「skip 数ゼロ」と「node が無ければ自動 skip」が並んで矛盾に見える | CI と verify-like-ci は Node を必須にしているので矛盾しない | `testing.md` に関係を明記 |
| AGENTS.md: `service/DataScopeService`、`scope.sales-own-data-only=true` | `service/security/DataScopeService`。設定は `m_system_config` の key | 修正 |
| AGENTS.md: 電子契約は `CloudSignClientImpl`（モック） | `service/cloudsign/CloudSignApiClientImpl`。`cloudsign.enabled`（既定 false）の kill switch | 修正 |
| AGENTS.md: `ai.provider=mock` で実 API 呼び出し無効 | 既定は `rule` | 修正 |

## あわせて削除したフォルダー

使われていないフォルダーを削除した（すべて git 管理下にあったので、履歴から戻せる）。テストと CI から参照しているものは無い。

| フォルダー | 中身 | 残る参照 |
|---|---|---|
| `.agents/` | 初期のエージェント用規則（UTF-8 と PowerShell 5.1 の文字化け対策）と、2026-12-07 に外した skills の gitlink 設定 | 規則は本文（Project overview）へ移した。`ReleaseWorkflowTest` のコメントと `.gitignore` の行は経緯の記録なので残した |
| `.opencode/`、`automation_profiles/` | 2026-08 の opencode 自動協働環境（impl/review の設定と task bridge） | 無し。これらを前提にしていた起動用の `start-services.bat`・`watchdog.ps1` も削除した |
| `disabled-tests/` | 2026-08 に一時退避した `StaffingPerformanceTest`・`StaffingBrowserMTest` の旧版 | 現行版は `src/test` に戻っている。`.kiro/specs/integration-test-plan/defect-catalog.md` に当時の記述 |
| `evidence/f00360f95d…/E2E-20260816-001/` | 2026-08-16 の結合テスト（Pilot・ITa・ITb）の実行証跡 244 件 | `ops/ita`・`ops/pilot` の一回限りの実行スクリプトと `.kiro/specs/integration-test-plan/` の記録 |
| `verification-evidence/nf07-w2a/` | NF07 SF-W2a の raw 証跡の SHA-256 一覧 1 件 | `.kiro/specs/privacy-retention-dsar/` と実行台帳の記録。他の `verification-evidence/` は元々ローカル保存で、repo に入っていたのはこれだけだった |

## コード側の参照の更新

ソースのコメントで CLAUDE.md の節を指していた箇所のうち、節が移ったものを新しいファイルへ向け直した: `MigrationScriptIntegrityTest`（V3/V8 の経緯 → `db-migrations.md`）、`FileApiControllerTest`（server 生成の種別 (a) → `file-storage.md`）、`EnumMessageTranslationTest`（i18n → `i18n.md`）、`IntegrationJobMapper`（Capacity → `capacity.md`）。本文に残った規則を指すもの（`BackupQuiesceProductionValidator`、`ScopeSourceWriterFenceTest`、`Issue517ComplianceGateSelectUiContractTest`）はそのまま。`.kiro/audits/` の過去の監査記録は当時の記録なので変更していない。
