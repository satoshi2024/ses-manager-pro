# Canonical Mapping & freee API Spike Specification

## 1. 基本原則 (G4 / G9 Gate)

1. **System of Record (SoR)**（#1564 総括・#1574 で書き換え。旧「総勘定元帳は自作しない」は廃止）:
   - **並行の間（第1期）**: 正式な帳簿は **freee会計**。本システムは自社帳簿（general-ledger、#1566〜）に同じ取引から仕訳を作り、毎月 freee の試算表と比べる控えとする（#1574 比較）。SES業務明細・請求工数・承認前データ・送信Job・照合の正は **SES Manager Pro (本システム)**。
   - **切り替えの後（第2期の最初の日から）**: 正式な帳簿は **本システム**。freee はデータを全部出して保存してから止める（切り替え確認表・送信停止・保存手順は #1574 の段8で実装済み）。期の途中では切り替えない（電子帳簿保存法 一問一答 問6・問20）。
   - **切り替え済み法人の送信停止（段8実装）**: 法人ごとに `GlLedgerSwitchService.isSwitched` で判定し、会計系ジョブ（売上・売上取消・BP仕入・経費・支払同期・入金消込反映と旧種別名。分類の正本は `FreeeAccountingJobTypes`）の新規登録と手動再試行を `error.gl.switch.freeeStopped` で拒否し、切り替え前に登録された未実行ジョブは Worker が理由 `GL_SWITCHED_FREEE_STOPPED` で取消して freee へ送らない。給与・勤怠（payroll接続）は対象外で、切り替え後も freee人事労務を使い続ける。月次締めの freee照合条件は締め・照合とも tenant全社母集団のため、全法人が切り替え済みのときだけ止める（一部法人のみの混在状態では条件を残す）。切り替え後の経費は `expense.accounting.provider=ledger`、入金は Trunk Web通帳CSV（口座ごとに `deposit_source=CSV`）へ切り替える運用とし、既定値は自動で変えない。
   - 切り替えの条件は、第1期の全部の月と決算が freee と「一致」（理由の無い差0件）であること等、#1574 の確認表による。条件を満たさなければ切り替えを1年延ばす。
2. **連携方式**:
   - freee Public API (OAuth 2.0 Authorization Code Flow)
   - API未対応・プラン制限時は CSV エクスポート/インポートへのフォールバック
   - DB transaction 外で非同期 Job (Outbox パターン) による送信
3. **一次資料・PROVISIONAL 仕様と本番 Release Gate**:
   - 一次資料: freee Developer Reference `https://developer.freee.co.jp/reference/accounting/reference` (Accounting API v1 / OpenAPI 3.0 specification), freee会計 API変更情報 `https://developer.freee.co.jp/info/accounting` (2026年7月税区分更新確認)。
   - 開発・単体/統合テスト・MySQL回帰は、上記公式仕様から作成した固定 contract fixture（`src/test/resources/fixtures/accounting/freee/`）に基づき実行する（`PROVISIONAL` 運用契約）。
   - 実契約プラン (Standard / Professional / Enterprise)、実本番 `company_id`、本番 Client ID / Client Secret、実本番マスタIDは本番Release Gate (`GATE-S15-FREEE-PROD`) として分離管理する。

---

## 2. 外部マスタ 10種別 正規識別子 & 検証エンドポイント仕様

| No | マッピング種別 (`object_type`) | 正規識別子型 | freee API エンドポイント / 一次資料 | 存在検証・照合ルール | freee 送信時ペイロード適用先 (JSON型) | 確認状態 |
|---|---|---|---|---|---|---|
| 1 | `CUSTOMER_PARTNER` | `id` (Numeric String) | `GET /api/1/partners/{id}?company_id={company_id}` (API v1) | `partner.id == external_id` かつ事業所一致 | deal `partner_id` (Number) | `PROVISIONAL` / Release Gate |
| 2 | `BP_PARTNER` | `id` (Numeric String) | `GET /api/1/partners/{id}?company_id={company_id}` (API v1) | `partner.id == external_id` かつ事業所一致 | deal `partner_id` (Number) | `PROVISIONAL` / Release Gate |
| 3 | `ACCOUNT_SALES` | `id` (Numeric String) | `GET /api/1/account_items?company_id={company_id}` (API v1) | 一覧走査で `account_item.id == external_id` | deal details `account_item_id` (Number) | `PROVISIONAL` / Release Gate |
| 4 | `ACCOUNT_PURCHASE` | `id` (Numeric String) | `GET /api/1/account_items?company_id={company_id}` (API v1) | 一覧走査で `account_item.id == external_id` | deal details `account_item_id` (Number) | `PROVISIONAL` / Release Gate |
| 5 | `ACCOUNT_EXPENSE` | `id` (Numeric String) | `GET /api/1/account_items?company_id={company_id}` (API v1) | 一覧走査で `account_item.id == external_id` | deal details `account_item_id` (Number) | `PROVISIONAL` / Release Gate |
| 6 | `TAX_SALES_10` | `tax_code` (Numeric Integer, 例: `34`) | `GET /api/1/taxes/companies/{company_id}` (API v1) | 一覧走査で `code == external_id` (Integer) | deal details `tax_code: 34` (Number) | `PROVISIONAL` / Release Gate |
| 7 | `TAX_PURCHASE_10` | `tax_code` (Numeric Integer, 例: `21`) | `GET /api/1/taxes/companies/{company_id}` (API v1) | 一覧走査で `code == external_id` (Integer) | deal details `tax_code: 21` (Number) | `PROVISIONAL` / Release Gate |
| 8 | `TAX_EXPENSE_10` | `tax_code` (Numeric Integer, 例: `21`) | `GET /api/1/taxes/companies/{company_id}` (API v1) | 一覧走査で `code == external_id` (Integer) | deal details `tax_code: 21` (Number) | `PROVISIONAL` / Release Gate |
| 9 | `SECTION` | `id` (Numeric String) | `GET /api/1/sections?company_id={company_id}` (API v1) | 一覧走査で `section.id == external_id` | deal details `section_id` (Number) | `PROVISIONAL` / Release Gate |
| 10 | `COST_CENTER` | `id` (Numeric String) | `GET /api/1/sections?company_id={company_id}` (API v1) | G4 決定: SECTION へ写像して照合 | deal details `section_id` (Number) | `PROVISIONAL` / Release Gate |

- **BP仕入の税区分の追加（#1610）**: 税率と控除割合で種別を選ぶ。内部キーは種別と同じ。

  | 種別 | 使う BP 支払 | freee の税区分（公開仕様のコード） |
  |---|---|---|
  | `TAX_PURCHASE_10` | 10%・全額控除（登録の有無の記録が無い行を含む） | 課対仕入10%（136、#1565 で実測） |
  | `TAX_PURCHASE_10_T80` / `_T70` / `_T50` / `_T30` | 10%・登録の無い相手。`t_bp_payment.deductible_ratio` の割合 | 課対仕入（控80）10%（189）/（控70）10%（234、#1565 で実測）/（控50）10%（190）/（控30）10%（258） |
  | `TAX_PURCHASE_8` | 8%・全額控除 | 事業所の一覧から選ぶ |
  | `TAX_PURCHASE_0` | 0% | 事業所の一覧から選ぶ（非課税・対象外） |

  - 出典: freee Developers Community「API仕様の変更について（税区分）」 https://developer.freee.co.jp/accounting/accounting-improvement/8133 、「インボイス制度における税区分追加について」 https://developer.freee.co.jp/accounting/accounting-improvement/6471 （2026-12-30 確認）。
  - コードはプログラムに書かず、管理者が freee の一覧から選んで照合する。経過措置の種別は、名称の割合・税率が合わない区分と返品の区分を照合で断る。
  - `vat` は全額控除の10%（136）だけに指定する。ほかは freee の計算に任せ、取引の金額は税込で一致させる。
  - 未登録の記録があるのに控除割合が無い行、控除割合0%、8%の経過措置は送らず、理由を出す。
  - **税理士に確かめる点**: 0%の BP 支払を非課税と対象外のどちらで登録するか。課税売上割合95%未満などで個別対応方式を使うときの「非対」「共対」の区分（今は種別ごとに1つだけ選ぶ）。
- **フェイルクローズ**: 上記の種別以外の未知の `object_type` は `return false`（検証失敗）。一覧取得が 200 OK であっても該当 ID / code が存在しない場合は `false`。
- **Canonical Snapshot 仕様**:
  `m_external_mapping.payload_snapshot` には生の外部レスポンス全体ではなく、以下の allow-list された標準 JSON のみを保存する。
  ```json
  {
    "objectType": "CUSTOMER_PARTNER",
    "externalId": "101",
    "externalCode": "CUST-001",
    "name": "株式会社クライアントA",
    "companyId": 99001,
    "verifiedAt": "2026-08-18T10:00:00Z"
  }
  ```

---

## 3. freee 業務連携 API 仕様

| 業務機能 | freee API エンドポイント | HTTP Method | 主な用途 |
|---|---|---|---|
| 売上連携 | `/api/1/deals` | POST | 承認済請求書の取引（収入・未決済）登録 |
| 売上取消 | `/api/1/deals/{id}` | DELETE | 取消請求書の取引削除 |
| 仕入連携 | `/api/1/deals` | POST | 承認済BP支払の取引（支出・未決済）登録 |
| 経費連携 | `/api/1/deals` | POST | 承認済要員経費の取引（支出・未決済）登録 |
| 支払照合 | `/api/1/deals/{id}` | GET | 個別取引の決済状況・決済日・金額同期 |
| 月次照合 | `/api/1/deals` | GET | `status=settled` の取引全件をPagination取得。deal発生日では絞らず、入金母集団は `payments[].date` を対象月でローカル抽出 |

### 共通ヘッダ & エラーハンドリング仕様
- 認証: `Authorization: Bearer <access_token>`
- 相関: `X-Freee-Request-ID` (レスポンスヘッダから取得し Job に記録)
- 冪等性: 送信時に `payload_snapshot` の UTF-8 SHA-256 ハッシュを `payload_hash` として記録
- レート制限 (429): `Retry-After` ヘッダに基づく Exponential Backoff + Jitter
- 認証失効 (401): `token_version` と 3段階リースによる multi-node 直列化 Token Refresh (1回のみ)。敗者ノードは `TOKEN_REFRESH_IN_PROGRESS` で待機・リトライ。連続 401 は FAILED (`status = 'REAUTH_REQUIRED'`)
- 入力エラー (400 / 422): リトライせず FAILED（人手修正待ち）
- プラン制限 (403): リトライせず FAILED（CSV フォールバックを案内）
