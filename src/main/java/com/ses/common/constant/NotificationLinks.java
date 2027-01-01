package com.ses.common.constant;

import com.ses.common.enums.FileKind;

/**
 * 通知リンク先ページルートの定数。
 *
 * 通知の遷移先 URL はここに集約し、各 {@code NotificationService.publish(...)} 呼び出しは
 * 本クラスの定数を参照する。ページルート（{@code *PageController} の実マッピング）とのずれで
 * リンク切れ（404）が起きるのを防ぐため、これらのリンクは {@code NotificationLinkRouteTest} が
 * リフレクションで全件列挙し、実在ルートへ解決されることを検証する。
 * 以後、通知リンクを追加する際は必ずここに定数として置くこと。
 *
 * 特定の件についての通知は、一覧の定数ではなく対象の ID を付ける関数（{@link #contract(Long)} など）を使う。
 * 一覧だけを開くと、どの件の通知かが分からない（#991）。移った先の画面は {@code SES.focusTarget}
 * （common.js）で対象を示す。関数のリンクも同じテストが検証する。
 */
public final class NotificationLinks {

    /** 契約一覧（/contract/list） */
    public static final String CONTRACT_LIST = "/contract/list";

    /** 契約更新カレンダー（/contract/renewal-calendar） */
    public static final String CONTRACT_RENEWAL_CALENDAR = "/contract/renewal-calendar";

    /** 請求書一覧（/invoice） */
    public static final String INVOICE = "/invoice";

    /** 提案カンバン（/proposal/kanban） */
    public static final String PROPOSAL_KANBAN = "/proposal/kanban";

    /** 案件一覧（/project/list） */
    public static final String PROJECT_LIST = "/project/list";

    /** 要員詳細の基底ルート（/engineer/detail）。ID はクエリで付与する。 */
    public static final String ENGINEER_DETAIL = "/engineer/detail";

    /** 勤怠グリッド（/work-record）— 勤怠提出の承認者向けリンク。 */
    public static final String WORK_RECORD = "/work-record";

    /** 要員のマイ勤怠（/my/timesheet）— 差戻し通知の要員向けリンク。 */
    public static final String MY_TIMESHEET = "/my/timesheet";

    /** ダッシュボード（/）— 資金繰り(CF)タブを含む経営KPI画面。 */
    public static final String DASHBOARD = "/";

    /** 承認inbox（/approval/inbox）— 承認申請通知の遷移先。 */
    public static final String APPROVAL_INBOX = "/approval/inbox";

    /** 承認ルート設定（/approval/routes）— 承認ルート設定不足通知の遷移先。 */
    public static final String APPROVAL_ROUTES = "/approval/routes";

    /** 注文一覧（/sales-order）— 注文未受領・注文請未返送通知の遷移先。 */
    public static final String SALES_ORDER = "/sales-order";

    /** 月次検収（/acceptance）— 検収未提出・期限超過・差戻し通知の遷移先。 */
    public static final String ACCEPTANCE = "/acceptance";

    // ---- S14 engineer-self-service-portal-v2 の要員本人向けリンク ----
    /** マイダッシュボード（/my/dashboard） */
    public static final String MY_DASHBOARD = "/my/dashboard";
    /** プロフィール・スキル申請（/my/profile）— 変更申請反映通知の遷移先。 */
    public static final String MY_PROFILE = "/my/profile";
    /** 給与明細（/my/payroll） */
    public static final String MY_PAYROLL = "/my/payroll";
    /** 経費申請（/my/expenses）— 会計連携・支払通知の遷移先。 */
    public static final String MY_EXPENSES = "/my/expenses";
    /** 1on1（/my/one-on-ones） */
    public static final String MY_ONE_ON_ONES = "/my/one-on-ones";
    /** サーベイ（/my/surveys）— キャンペーン配信通知の遷移先。 */
    public static final String MY_SURVEYS = "/my/surveys";

    /** タスク（/todo） */
    public static final String TODO = "/todo";
    /** 雇用勤怠の管理（/work-record/attendance） */
    public static final String ATTENDANCE = "/work-record/attendance";
    /** BP会社（/bp-company） */
    public static final String BP_COMPANY = "/bp-company";
    /** 監査ログ（/audit-log） */
    public static final String AUDIT_LOG = "/audit-log";
    /** 利用者管理（/user/list）— 管理者のアカウント変更通知の遷移先（#1006） */
    public static final String USER_LIST = "/user/list";
    /** 自分の安全の設定（/security/settings）— 認証アプリ関連の本人通知の遷移先（#1006）。開けない閲覧者には通知の一覧で外す */
    public static final String SECURITY_SETTINGS = "/security/settings";
    /** 資産台帳（/asset/list） */
    public static final String ASSET_LIST = "/asset/list";
    /** 外部アカウント（/asset/accounts） */
    public static final String ASSET_ACCOUNTS = "/asset/accounts";
    /** 貸与資産の本人画面（/my/assets） */
    public static final String MY_ASSETS = "/my/assets";
    /** 休暇申請の本人画面（/my/leave） */
    public static final String MY_LEAVE = "/my/leave";
    /** 入退場の手続きの本人画面（/my/lifecycle） */
    public static final String MY_LIFECYCLE = "/my/lifecycle";
    /** 資格・学習・スキルギャップ（/certification-learning-skill-gap） */
    public static final String CERTIFICATION = "/certification-learning-skill-gap";
    /** 要員一覧（/engineer/list）— スキルシート・写真を上げ直す画面。 */
    public static final String ENGINEER_LIST = "/engineer/list";
    /** 案件メールの取込（/project-ingestion） */
    public static final String PROJECT_INGESTION = "/project-ingestion";
    /** 外部要員メールの取込（/bp-availability-ingestion） */
    public static final String BP_AVAILABILITY_INGESTION = "/bp-availability-ingestion";
    /** 派遣管理（/dispatch-management）— 労使協定・マージン率・事業報告の期限の通知の遷移先。 */
    public static final String DISPATCH_MANAGEMENT = "/dispatch-management";
    /** 健康管理（/health）— 健康担当・就業制限の通知の遷移先。割当ての無い人は開けない。 */
    public static final String HEALTH = "/health";
    /** 本人の健康（/profile/health）— 認証済み全員が自分の分だけ開ける本人画面。 */
    public static final String PROFILE_HEALTH = "/profile/health";
    /** ストレスチェック（/health/stress-checks）— ストレスチェック担当への通知の遷移先。 */
    public static final String HEALTH_STRESS = "/health/stress-checks";
    /** カレンダー接続の設定（/profile/calendar）— 再接続の本人通知の遷移先。 */
    public static final String PROFILE_CALENDAR = "/profile/calendar";
    /** 面談の予定一覧（/interview/list）— 社内参加者あての面談の通知の遷移先。要員は開けない。 */
    public static final String INTERVIEW_LIST = "/interview/list";
    /** 本人の面談（/my/interviews）— 要員本人あての面談の通知の遷移先。 */
    public static final String MY_INTERVIEWS = "/my/interviews";
    /** 本人の待遇明示・労働条件通知書（/my/treatment-statements）— 交付の本人通知の遷移先。 */
    public static final String MY_TREATMENT_STATEMENTS = "/my/treatment-statements";
    /** 1on1（/one-on-ones）— 1on1の状態変更の通知の遷移先。 */
    public static final String ONE_ON_ONES = "/one-on-ones";
    /** 雇用契約の期限（/labor-contract-deadlines）— 期限の通知の遷移先。 */
    public static final String LABOR_CONTRACT_DEADLINES = "/labor-contract-deadlines";
    /** 候補者詳細の基底ルート（/candidate/detail）。ID はクエリで付与する。 */
    public static final String CANDIDATE_DETAIL = "/candidate/detail";
    /** 会計仕訳・下書き画面（/general-ledger/entries）— 貸借整合点検の異常通知の遷移先。 */
    public static final String GENERAL_LEDGER_ENTRIES = "/general-ledger/entries";
    /** 会計・支払連携（/accounting/integration）— freee日次上限通知の遷移先（#1716） */
    public static final String ACCOUNTING_INTEGRATION = "/accounting/integration";
    /** eLTAX・地方税の申告画面（/general-ledger/eltax）— 償却資産申告の12月通知の遷移先。 */
    public static final String GENERAL_LEDGER_ELTAX = "/general-ledger/eltax";

    private NotificationLinks() {
    }

    /** 要員詳細への遷移リンク（/engineer/detail?id={id}） */
    public static String engineerDetail(Long engineerId) {
        return ENGINEER_DETAIL + "?id=" + engineerId;
    }

    /** 候補者詳細への遷移リンク（/candidate/detail?id={id}） */
    public static String candidateDetail(Long candidateId) {
        return CANDIDATE_DETAIL + "?id=" + candidateId;
    }

    /** 申請の詳細（申請者・管理者向け。/approval/requests/{id}） */
    public static String approvalRequest(Long requestId) {
        return "/approval/requests/" + requestId;
    }

    /** 承認者へ処理を頼む通知のリンク。先に処理された申請では「処理済み」と出す。 */
    public static String approvalToHandle(Long requestId) {
        return approvalRequest(requestId) + "?from=notification";
    }

    /** 契約の詳細（/contract/detail/{id}） */
    public static String contract(Long contractId) {
        return "/contract/detail/" + contractId;
    }

    /** 契約更新カレンダーの対象の契約 */
    public static String contractRenewal(Long contractId) {
        return CONTRACT_RENEWAL_CALENDAR + "?contractId=" + contractId;
    }

    /** 提案カンバンの対象の提案 */
    public static String proposal(Long proposalId) {
        return PROPOSAL_KANBAN + "?proposalId=" + proposalId;
    }

    /** 案件の詳細（/project/detail?id={id}） */
    public static String project(Long projectId) {
        return "/project/detail?id=" + projectId;
    }

    /** 注文の詳細を開く（/sales-order?openId={id}） */
    public static String salesOrder(Long orderId) {
        return SALES_ORDER + "?openId=" + orderId;
    }

    /** 請求書の行を示す（/invoice?openId={id}）。督促モーダルを開く {@code invoiceId} は使わない（#652）。 */
    public static String invoice(Long invoiceId) {
        return INVOICE + "?openId=" + invoiceId;
    }

    /** BP支払の行を示す */
    public static String bpPayment(String workMonth, Long bpPaymentId) {
        return INVOICE + "?tab=bp-payment&month=" + workMonth + "&bpPaymentId=" + bpPaymentId;
    }

    /** 雇用勤怠の対象月・要員の行を示す */
    public static String attendance(String month, Long engineerId) {
        return ATTENDANCE + "?month=" + month + "&engineerId=" + engineerId;
    }

    /** 勤怠グリッドの対象月・契約の行を示す */
    public static String workRecord(String month, Long contractId) {
        return WORK_RECORD + "?month=" + month + "&contractId=" + contractId;
    }

    /** マイ勤怠の対象月 */
    public static String myTimesheet(String month) {
        return MY_TIMESHEET + "?month=" + month;
    }

    /** タスクの行を示す */
    public static String task(Long taskId) {
        return TODO + "?taskId=" + taskId;
    }

    /** リスクに当たるBP会社だけを出す（risk は {@code UNCHECKED} / {@code PAYMENT}） */
    public static String bpRisk(String risk) {
        return BP_COMPANY + "?risk=" + risk;
    }

    /** 緊急アクセスの監査ログだけを出す */
    public static String breakGlassAudit(Long incidentId) {
        return AUDIT_LOG + "?uri=/api/security/break-glass/incidents/" + incidentId;
    }

    /** 利用者の権限グループの変更の監査ログだけを出す */
    public static String permissionGroupAudit(Long userId) {
        return AUDIT_LOG + "?uri=/api/permission-groups/users/" + userId;
    }

    /** 資産台帳の行を示す */
    public static String asset(Long assetId) {
        return ASSET_LIST + "?assetId=" + assetId;
    }

    /** 貸与資産の本人画面の行を示す（要員は資産台帳を開けない） */
    public static String myAsset(Long assetId) {
        return MY_ASSETS + "?assetId=" + assetId;
    }

    /** 外部アカウントの行を示す */
    public static String externalAccount(Long accountId) {
        return ASSET_ACCOUNTS + "?accountId=" + accountId;
    }

    /** 要員の資格の一覧を開き、対象の資格を示す */
    public static String certification(Long engineerId, Long certificationId) {
        return CERTIFICATION + "?engineerId=" + engineerId + "&certificationId=" + certificationId;
    }

    /** 本人の経費申請の行を示す */
    public static String myExpense(Long expenseId) {
        return MY_EXPENSES + "?openId=" + expenseId;
    }

    /** 本人の休暇申請の行を示す */
    public static String myLeave(Long leaveId) {
        return MY_LEAVE + "?openId=" + leaveId;
    }

    /** 本人のサーベイの回答を開く */
    public static String mySurvey(Long campaignId) {
        return MY_SURVEYS + "?campaignId=" + campaignId;
    }

    /** 入退場の手続きの詳細（/lifecycle/{id}） */
    public static String lifecycle(Long caseId) {
        return "/lifecycle/" + caseId;
    }

    /** 月次管理レポートの受取画面（#1220。再認証の窓を出してから落とす。download APIへ直接送らない） */
    public static String managementReport(Long deliveryId) {
        return "/management-reports?delivery=" + deliveryId;
    }

    /** 本人の資格・学習計画（/my/certification-learning-skill-gap） */
    public static final String MY_CERTIFICATION = "/my/certification-learning-skill-gap";

    /**
     * 再検査が終わったファイルを上げ直す画面。登録が完了していないため指せる行は無く、
     * 種別ごとの upload の画面を開く。種別から決められない時はダッシュボード。
     */
    public static String fileUpload(String fileKind) {
        // CONTRACT_DOCUMENT など enum に無い種別も保存されているため、valueOf でなく名前で比べる。
        if (FileKind.SKILL_SHEET.name().equals(fileKind) || FileKind.PHOTO.name().equals(fileKind)) {
            return ENGINEER_LIST;
        }
        if (FileKind.PROJECT_EMAIL.name().equals(fileKind)) {
            return PROJECT_INGESTION;
        }
        if (FileKind.BP_EMAIL.name().equals(fileKind)) {
            return BP_AVAILABILITY_INGESTION;
        }
        return DASHBOARD;
    }

    /** 顧客詳細への遷移リンク（/customer/{id}） */
    public static String customer(Long customerId) {
        return "/customer/" + customerId;
    }

    /**
     * 請求書一覧の対象月への遷移リンク（/invoice?month={billingMonth}）。
     * invoice.js は {@code month} を請求月の絞り込みにだけ使う。{@code invoiceId} は
     * 督促モーダルを開くため、督促でない通知には付けない（#652）。
     * 月の形式（YYYY-MM）でなければ絞り込みなしの一覧にする。
     */
    public static String invoiceMonth(String billingMonth) {
        if (billingMonth == null || !billingMonth.matches("\\d{4}-(0[1-9]|1[0-2])")) {
            return INVOICE;
        }
        return INVOICE + "?month=" + billingMonth;
    }

    /** 月次検収への遷移リンク（/acceptance?workMonth={workMonth}） */
    public static String acceptance(String workMonth) {
        if (workMonth == null || workMonth.isBlank()) {
            return ACCEPTANCE;
        }
        return ACCEPTANCE + "?workMonth=" + workMonth;
    }

    /** 外部要員在庫の未確認（確認待ち）だけを出す一覧（#1205。既定の「すべて」は未確認を含まない） */
    public static String bpAvailabilityPending() {
        return "/bp-availability/list?status=%E6%9C%AA%E7%A2%BA%E8%AA%8D";
    }

    /** 法定文書台帳の文書詳細（/document/detail/{id}。BP提出物の通知先。#1205） */
    public static String document(Long documentId) {
        return "/document/detail/" + documentId;
    }

    /** 月次検収への遷移リンク（/acceptance?workMonth={workMonth}&acceptanceId={id}） */
    public static String acceptance(String workMonth, Long id) {
        if (id == null) {
            return acceptance(workMonth);
        }
        if (workMonth == null || workMonth.isBlank()) {
            return ACCEPTANCE + "?acceptanceId=" + id;
        }
        return ACCEPTANCE + "?workMonth=" + workMonth + "&acceptanceId=" + id;
    }
}
