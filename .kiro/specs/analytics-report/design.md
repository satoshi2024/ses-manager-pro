# Design Document — 稼動分析・帳票出力(P7)

## 退社済み要員と外部アカウントの扱い（2026-12-17。#697）

入社・退社は system の中の変更だけで行い、外部のアカウント（外部 provider）とは接続しない。本番は `external-account.provider: none` のままとし、退社の完了では外部アカウントを「手動確認待ち」（`REVOKE_MANUAL_PENDING`）として登録するだけで送信・再試行・警報を繰り返さない。担当者が外部のサービスで手で止めた後、外部アカウント画面または `POST /api/external-accounts/{id}/confirm-revoke` で確認結果を記録する。

退社しても data は削除しない。要員は `status`（`Bench` 等）を変えず、`t_engineer.resigned_at` に退社基準日（anchorDate）が入る（V224。復職・入社の完了でNULLへ戻る）。退社済みの要員は既定で要員一覧・検索・マッチング・KPI・離職リスク・通知・一括操作から外れる。管理者・人事は要員一覧の「退社済みを表示」（`includeResigned`）で退社済みの要員と過去の記録（契約・精算・資格・手続きの案件）を見られる。紐付けの解除では記録を消さず履歴表 `t_engineer_account_link_history` へ移し、復職で同じ要員を再び紐付けられる。

## 1. 依存追加(`pom.xml`)

```xml
<dependency>
    <groupId>org.apache.poi</groupId>
    <artifactId>poi-ooxml</artifactId>
    <version>5.2.5</version>
</dependency>
```

## 2. 稼動分析サービス(`service/AnalyticsService` + impl)

```java
public interface AnalyticsService {
    List<UtilizationPointDto> utilizationTrend(int months);  // 直近N月
    List<BenchEngineerDto> benchList();
}
```

- `utilizationTrend`: 月末日ごとに
  - 稼動要員数 = `t_contract` で `status='稼動中'相当の期間判定`(start_date <= 月末 AND (end_date IS NULL OR end_date >= 月末) AND status IN ('稼動中','終了'))の distinct engineer_id 数
  - 在籍要員数 = その時点で登録済み(created_at <= 月末)かつ未削除の要員数
  - 稼動率 = 稼動 ÷ 在籍(分母0は null)
  実装は要員・契約を各1クエリで取得しメモリ集計(既存 `DashboardServiceImpl` の集計スタイルに合わせる)。
- `benchList`: status='Bench' の要員に対し、最終契約終了日(無ければ created_at)から経過日数を算出。
  契約は engineer_id IN (...) の1クエリで取得し `Map` 化(N+1 禁止)。
  `BenchEngineerDto`: engineerId / fullName / benchDays / expectedUnitPrice / availableDate / skillNames(P1 導入済みなら列挙、未導入なら空)。

## 3. Excel 出力(`service/export/ExcelExportService`)

```java
@Service
public class ExcelExportService {
    public byte[] exportEngineers(List<Engineer> rows);          // 要員一覧
    public byte[] exportContracts(List<ContractExportDto> rows); // 契約一覧(要員名・案件名解決済み)
    public byte[] exportMonthlyRevenue(int fiscalYear, List<MonthlyRevenueDto> rows);
}
```

- `SXSSFWorkbook`(ストリーミング)を使用。共通ヘルパー `createHeaderRow(Sheet, String...)` /
  日付 `yyyy/mm/dd`・金額 `#,##0` の `CellStyle` を1箇所で定義。
- 列幅は `setColumnWidth` 固定値(`autoSizeColumn` は日本語で崩れやすい & SXSSF 非対応のため使わない)。

### API(`controller/api/ExportApiController`)

| メソッド | パス | 権限(既存メニューの api_prefix に追従) |
|---|---|---|
| GET | `/api/engineers/export?fullName=&status=&employmentType=&skillIds=` | engineer |
| GET | `/api/contracts/export?status=...` | contract |
| GET | `/api/dashboard/revenue-export?fiscalYear=` | dashboard |

エンドポイントを既存 prefix 配下に置くことでメニュー権限がそのまま効く。実装は各既存 ApiController に追記でもよいが、
POI 依存を1箇所に集めるため `ExportApiController`(`@RequestMapping` をメソッド単位でフルパス指定)を推奨。

```java
return ResponseEntity.ok()
    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
    .header(HttpHeaders.CONTENT_DISPOSITION,
        "attachment; filename*=UTF-8''" + URLEncoder.encode("要員一覧_20260712.xlsx", StandardCharsets.UTF_8))
    .body(bytes);
```

※ ダウンロードは `$.ajax` ではなく `window.location.href = url + '?' + $.param(currentFilters)` で発火
(`common.js` のセッション切れ検知 ajaxSetup と干渉しないよう注意)。

## 4. 画面

- `controller/page/AnalyticsPageController`(`GET /analytics` → `analytics/index`)+
  `templates/analytics/index.html` + `modules/analytics.js`:
  - 上段: 稼動率推移グラフ(Chart.js 折れ線 + 棒の複合、base.html で読込済み)
  - 下段: Bench 一覧テーブル(30日超=警告色 / 60日超=危険色、行アクション: 詳細・マッチング)
- 各一覧画面(engineer / contract / dashboard)に「Excel出力」ボタンを追加。
- メニューシード(006 か専用 007 に含める。P6 と同時なら 006 に同梱):

```sql
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
VALUES ('analytics', '稼動分析', '/analytics', '/api/analytics', 65);
-- t_role_menu: 管理者/営業/マネージャー
```

- `GET /api/analytics/utilization-trend?months=12`、`GET /api/analytics/bench` を `AnalyticsApiController` に。

## 5. テスト

- `AnalyticsServiceImplTest`(H2): 月末境界(月末開始・月末終了の契約)、分母0、Bench 経過日数(契約あり/なし)。
- `ExcelExportServiceTest`: 生成した bytes を `XSSFWorkbook` で読み戻しヘッダー・行数・セル値を検証。
- グラフは dataviz 上の手動確認(Demo)で担保。
