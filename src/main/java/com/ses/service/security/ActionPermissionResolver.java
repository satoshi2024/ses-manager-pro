package com.ses.service.security;

import java.util.Locale;
import java.util.Map;

/** URIとHTTP methodをaction keyへ正規化する。業務APIは未登録のまま通過させない。 */
public final class ActionPermissionResolver {

    /** 後段filter・break-glassが同じ解決結果を使うためのrequest属性。 */
    public static final String REQUEST_ACTION_ATTRIBUTE =
            ActionPermissionResolver.class.getName() + ".ACTION";

    private static final Map<String, String> RESOURCE_NAMES = Map.ofEntries(
            Map.entry("ai", "ai"),
            Map.entry("analytics", "analytics"),
            Map.entry("assets", "asset"),
            Map.entry("asset-assignments", "asset"),
            Map.entry("asset-inventory", "asset"),
            Map.entry("autocomplete", "autocomplete"),
            Map.entry("audit-logs", "audit"),
            // approval-workflow-internal-control(S07)。未登録のままだと/api/approval/**が
            // 管理者を含む全roleで403になる(CRM-R2-P1-01と同じ罠)。V75の権限seedと対にする。
            Map.entry("approval", "approval"),
            Map.entry("bp-availabilities", "bp-availability"),
            Map.entry("bp-companies", "bp-company"),
            // BP所属履歴(S03)。未登録のままだと/api/bp-affiliations/**が管理者を含む全roleで
            // 403になる（CRM-R2-P1-01と同じ罠）。bp-company権限で到達させる。
            Map.entry("bp-affiliations", "bp-company"),
            // BP移行例外一覧(S03)。管理者専用APIだが、未登録だと管理者bypassより前にdenyされる。
            Map.entry("bp-migrations", "bp-migration"),
            Map.entry("bp-availability-ingestions", "bp-availability-ingestion"),
            Map.entry("candidates", "candidate"),
            Map.entry("cashflow", "cashflow"),
            Map.entry("compliance", "compliance"),
            // 派遣コンプライアンスG2 gate（R23-P1-01 §5）。未登録のままだと/api/compliance-gate/**が
            // 管理者を含む全roleで403になる（CRM-R2-P1-01と同じ罠）。V102_2のm_menu seedと対にする。
            Map.entry("compliance-gate", "compliance-gate"),
            Map.entry("contract-documents", "contract-document"),
            Map.entry("digital-invoices", "digital-invoice"),
            // 機能の開放（feature-enablement-console FE-RQ-012）。V203 の m_menu seed と対にする（未登録だと /api/feature-enablement/**
            // が管理者を含む全roleで403になる。CRM-R2-P1-01と同じ罠）。管理者専用で、非管理者のgroupへ feature-enablement.* を seed
            // しない（role-admin の '*' で通る）。group の無い利用者は AuthorizationServiceImpl.isAdminOnlyAction の接頭辞で拒否する。
            Map.entry("feature-enablement", "feature-enablement"),
            Map.entry("inbound-invoices", "inbound-invoice"),
            Map.entry("contracts", "contract"),
            Map.entry("copilot", "copilot"),
            Map.entry("certification-learning-gap", "certification-learning-gap"),
            // CRM(S08)。ここへ登録しないと resolve() が null を返し、V73が m_menu へ入れた
            // path_prefix='/crm/leads' に MenuPermissionFilter がヒットした時点で
            // 管理者bypassより前に deny() される（＝全roleで403）。R08 Round 2 CRM-R2-P1-01。
            Map.entry("crm", "crm"),
            Map.entry("customers", "customer"),
            Map.entry("dashboard", "dashboard"),
            Map.entry("documents", "document"),
            Map.entry("email-templates", "email"),
            // engineer-self-service-portal-v2(S14/V105)。未登録のままだと/api/engineer-change-requests等が
            // 管理者を含む全roleで403になる（CRM-R2-P1-01と同じ罠）。V105の権限seedと対にする。
            Map.entry("engineer-change-requests", "engineer-change-request"),
            Map.entry("expense-requests", "expense-request"),
            Map.entry("external-accounts", "asset"),
            Map.entry("licenses", "asset"),
            Map.entry("one-on-ones", "one-on-one"),
            Map.entry("surveys", "survey"),
            Map.entry("accounting", "accounting"),
            Map.entry("engineers", "engineer"),
            Map.entry("files", "file"),
            // 隔離中のファイル（V210）。管理者専用で、非管理者の group へ file-quarantine.* を seed しない（group の無い利用者は
            // AuthorizationServiceImpl.isAdminOnlyAction の接頭辞で拒否する）。menu の seed と対にする。
            Map.entry("file-quarantine", "file-quarantine"),
            Map.entry("identity-providers", "identity-provider"),
            // NF-05 B2 inbound DLQ admin API。未登録だと/api/integration-hub/**が
            // 管理者bypassより前に403になる（CRM-R2-P1-01 / R-NF05 P1-001と同型）。
            Map.entry("integration-hub", "integration-hub"),
            Map.entry("invoices", "invoice"),
            // attendance-leave-overtime-compliance(S11/T071)。未登録のままだと/api/leaveが
            // 管理者を含む全roleで403になる(CRM-R2-P1-01と同じ罠)。V98の権限seedと対にする。
            Map.entry("leave", "leave"),
            Map.entry("lifecycle", "lifecycle"),
            Map.entry("management-accounting", "management-accounting"),
            // 定期管理レポート(NF-10)。V112のm_menu/api_prefixと対にして、
            // 未登録rootが管理者を含む全roleで403になることを防ぐ。
            Map.entry("management-reports", "management-report"),
            Map.entry("monthly-closing", "monthly-closing"),
            Map.entry("my", "my"),
            Map.entry("my-assets", "my"),
            Map.entry("notifications", "notifications"),
            Map.entry("organizations", "organization"),
            Map.entry("payroll", "payroll"),
            Map.entry("permission-groups", "permission"),
            // NF07 privacy（W-5）。/api/privacy/** と /privacy/** は resolve() 冒頭の専用分岐が解決するため、
            // ここでの登録は isKnownAction() の判定用である。登録すると privacy.* が既知actionになるので、
            // AuthorizationServiceImpl の legacy fallback 先頭と BreakGlassServiceImpl で privacy. を同じ変更で拒否している
            // （片方だけだと legacy と break-glass が privacy を通す。Plan Review 注意事項1）。
            Map.entry("privacy", "privacy"),
            // external-customer-bp-portal(S13)。未登録のままだと/api/portal-admin/**が
            // 管理者を含む全roleで403になる（CRM-R2-P1-01と同じ罠）。V104の権限seedと対にする。
            Map.entry("portal-admin", "portal-admin"),
            Map.entry("profile", "profile"),
            Map.entry("project-ingestions", "project-ingestion"),
            Map.entry("projects", "project"),
            Map.entry("proposals", "proposal"),
            Map.entry("quotations", "quotation"),
            Map.entry("reconciliation", "reconciliation"),
            Map.entry("resume-ingestions", "resume-ingestion"),
            Map.entry("role-menus", "permission"),
            // order-acceptance-workflow(S09)。未登録のままだと/api/sales-orders・/api/acceptancesが
            // 管理者を含む全roleで403になる(CRM-R2-P1-01と同じ罠)。V80の権限seedと対にする。
            Map.entry("sales-orders", "sales-order"),
            Map.entry("acceptances", "acceptance"),
            Map.entry("sales-performance", "sales-performance"),
            Map.entry("skill-tags", "skill-tag"),
            Map.entry("skillsheet-templates", "skillsheet-template"),
            Map.entry("system-configs", "system-config"),
            Map.entry("users", "user"),
            Map.entry("work-records", "work-record"),
            // 休日の設定（V210）。m_menu・HR の work-calendar.* の seed と対にする（未登録だと管理者を含む全roleで403になる）。
            // 参照は管理者と HR、登録・変更は管理者だけ（AuthorizationServiceImpl.isAdminOnlyAction）。
            Map.entry("work-calendars", "work-calendar"),
            Map.entry("search", "search"),
            Map.entry("tasks", "task"),
            Map.entry("saved-views", "saved-view"),
            Map.entry("batch-operations", "batch-operation"),
            // customer-success-service-desk (NF02)
            Map.entry("service-desk", "service-desk"),
            Map.entry("customer-success", "customer-health"),
            Map.entry("customer-health", "customer-health"),
            Map.entry("customer-qbr", "customer-qbr")
    );

    private ActionPermissionResolver() {
    }

    public static String resolve(String method, String uri) {
        if (uri == null || method == null) {
            return null;
        }
        method = method.toUpperCase(Locale.ROOT);
        int queryIndex = uri.indexOf('?');
        if (queryIndex >= 0) {
            uri = uri.substring(0, queryIndex);
        }
        // NF07 privacy は画面判定（/api/ 以外）・export・download の判定より前に解決する。後ろに置くと
        // /privacy/** が resolvePageAction で null（action判定の素通し）になり、/api/privacy/dsar/1/export が
        // export.execute、.../download や .pdf が file.download に解決され、営業・要員が持つactionで通過してしまう。
        if (isPrivacyPath(uri)) {
            return resolvePrivacyAction(method, uri);
        }
        if ("/".equals(uri)) {
            return "dashboard.view";
        }
        // 緊急の手続（一覧・起票・承認・終了）と緊急の口座の登録し直し（ENT-BREAKGLASS-UI）。管理者だけの action で、どの group にも
        // seed しない（role-admin の '*' と管理者の短絡で通る）。既知の resource でないため、group の無い利用者の legacy の判定と
        // break-glass の session の許可の一覧（起票の時に未知の action を拒む）にも入らない。
        if (matchesPrefix(uri, "/api/security/break-glass")) {
            return "break-glass.manage";
        }
        if (matchesPrefix(uri, "/api/admin/nf02-nf03/ownership-repair")) {
            return "ownership-repair.manage";
        }
        if ("POST".equals(method) && uri.matches("/api/security/mfa/\\d+/reset")
                || "GET".equals(method) && uri.matches("/api/security/mfa/\\d+/reset-impact")) {
            return "mfa.reset";
        }
        // MFA/sessionはログイン完了に必要な認証基盤APIで、業務permission groupの対象外。
        if (matchesPrefix(uri, "/api/security")) {
            return null;
        }
        if (!uri.startsWith("/api/")) {
            // break-glass検証はMenuPermissionFilterより前に行うため、pageも同じactionへ正規化する。
            // 画面の直下resourceだけを静的allow-list化し、未知pageはnull（fail-closed）のままにする。
            return resolvePageAction(method, uri);
        }
        String remainder = uri.substring("/api/".length());
        int slash = remainder.indexOf('/');
        String root = slash >= 0 ? remainder.substring(0, slash) : remainder;
        if (root.isBlank()) {
            return null;
        }
        if ("import-center".equals(root)) {
            return resolveImportCenterAction(method, uri);
        }
        String resource = RESOURCE_NAMES.get(root);
        if (resource == null) {
            return null;
        }
        // 資産貸与証跡のdetail/downloadはDocumentLinkをserviceで再認可する本人向けaction。
        // 要員のpermission groupはmy.*のみを持つため、通常のdocument.view/file.downloadへ
        // 置き換えず、同じ本人向けactionで入口だけを開ける。
        if ("GET".equals(method)
                && (uri.matches("/api/documents/\\d+")
                || uri.matches("/api/documents/\\d+/versions/\\d+/download"))) {
            return "my.asset.view";
        }
        // 本人ポータルの資格CSV出力・証憑downloadは本人scopeをserviceで再認可する本人向けaction。
        // 要員はmy.*しか持たないためexport.execute/file.downloadへ解決すると常に403になる（#487）。
        // 対象はこの2経路だけに限定し、他人のデータへの権限は広げない。
        if ("GET".equals(method)
                && ("/api/my/certification-learning-gap/export".equals(uri)
                || uri.matches("/api/my/certification-learning-gap/certifications/\\d+/evidence/\\d+/versions/\\d+/download"))) {
            return "my.view";
        }
        if (isExportPath(uri)) {
            return "export.execute";
        }
        if ("POST".equals(method) && uri.matches("/api/sales-orders/\\d+/acknowledgement-pdf")) {
            return "sales-order.edit";
        }
        if ("POST".equals(method) && uri.matches("/api/acceptances/\\d+/document")) {
            return "file.upload";
        }
        if ("GET".equals(method) && uri.matches("/api/sales-orders/\\d+/acknowledgement-pdf/download")) {
            return "file.download";
        }
        if ("GET".equals(method) && uri.matches("/api/sales-orders/\\d+/documents/\\d+/download")) {
            return "file.download";
        }
        if ("GET".equals(method) && uri.matches("/api/acceptances/\\d+/document/download")) {
            return "file.download";
        }
        if (isDownloadPath(uri)) {
            return "file.download";
        }
        if (matchesPrefix(uri, "/api/permission-groups")) {
            return "permission.manage";
        }
        if (matchesPrefix(uri, "/api/role-menus")) {
            return "permission.manage";
        }
        if (matchesPrefix(uri, "/api/audit-logs")) {
            return "audit.security.view";
        }
        if (matchesPrefix(uri, "/api/users")) {
            return action("user", method);
        }
        // 全ての組織への法人の割当ては、組織の登録（organization.create）と別の action にする。同じにすると、営業・HR・マネージャーの
        // group の organization.* と、組織の登録だけを許した緊急アクセスで、全社の法人の付替えまで通ってしまう。
        if (matchesPrefix(uri, "/api/organizations/legal-entity")) {
            return "GET".equals(method) || "HEAD".equals(method)
                    ? "organization.legal-entity.view" : "organization.legal-entity.manage";
        }
        if (matchesPrefix(uri, "/api/files") && uri.endsWith("/rescan") && "POST".equals(method)) {
            return "file.scan.retry";
        }
        if (matchesPrefix(uri, "/api/files")) {
            return "GET".equals(method) ? "file.download" : "file.upload";
        }
        if (matchesPrefix(uri, "/api/engineers")) {
            return action("engineer", method);
        }
        // 顧客配下でもCRMの接点・活動・タイムラインは顧客マスタ権限ではなく
        // CRM権限で保護する。一般顧客APIの分岐より先に解決すること。
        if (isCrmCustomerPath(uri)) {
            return action("crm", method);
        }
        if (matchesPrefix(uri, "/api/customers")) {
            return action("customer", method);
        }
        if (matchesPrefix(uri, "/api/projects")) {
            return action("project", method);
        }
        if (matchesPrefix(uri, "/api/proposals")) {
            return action("proposal", method);
        }
        if (matchesPrefix(uri, "/api/contracts")) {
            return action("contract", method);
        }
        if (matchesPrefix(uri, "/api/invoices")) {
            return action("invoice", method);
        }
        if (matchesPrefix(uri, "/api/documents")) {
            return action("document", method);
        }
        if (matchesPrefix(uri, "/api/payroll")) {
            return "payroll.view";
        }
        if (matchesPrefix(uri, "/api/work-records")
                && (uri.endsWith("/approve") || uri.endsWith("/reject"))) {
            return "work-record.approve";
        }
        if (matchesPrefix(uri, "/api/search")) {
            return "search.view";
        }
        if (matchesPrefix(uri, "/api/tasks")) {
            return action("task", method);
        }
        if (matchesPrefix(uri, "/api/saved-views")) {
            return action("saved-view", method);
        }
        if (matchesPrefix(uri, "/api/batch-operations")) {
            return action("batch-operation", method);
        }
        if ("POST".equals(method) && uri.matches("/api/integration-hub/inbound-events/[^/]+/replay")) {
            return "integration.webhook.replay";
        }
        if (matchesPrefix(uri, "/api/customer-success/health/snapshots")
                || matchesPrefix(uri, "/api/service-desk/health/snapshots")) {
            return "customer-health.snapshot";
        }
        if (matchesPrefix(uri, "/api/customer-success/health")) {
            return "customer-health.view";
        }
        if (matchesPrefix(uri, "/api/customer-success/qbrs")) {
            return action("customer-qbr", method);
        }
        // 顧客ヘルスは2つのURL aliasで公開しているため、snapshot/viewとも同一actionへ正規化する。
        if (matchesPrefix(uri, "/api/service-desk/health")) {
            return "customer-health.view";
        }
        if (matchesPrefix(uri, "/api/service-desk/policies")) {
            return "service-desk.view";
        }
        if (matchesPrefix(uri, "/api/service-desk")) {
            return action("service-desk", method);
        }
        return action(resource, method);
    }

    /** inventoryに登録済みのactionだけをlegacy/default group互換対象にする。 */
    public static boolean isKnownAction(String actionKey) {
        if (actionKey == null || actionKey.isBlank()) {
            return false;
        }
        if (actionKey.equals("export.execute") || actionKey.equals("file.download")
                || actionKey.equals("file.upload") || actionKey.equals("file.scan.retry")
                || actionKey.equals("permission.manage") || actionKey.equals("audit.security.view")
                || actionKey.equals("mfa.reset") || actionKey.equals("sales-order.edit")
                || actionKey.equals("integration.webhook.replay")
                || actionKey.equals("ownership-repair.manage")) {
            return true;
        }
        int separator = actionKey.indexOf('.');
        String resource = separator > 0 ? actionKey.substring(0, separator) : actionKey;
        return RESOURCE_NAMES.containsValue(resource);
    }

    /** 業務scope判定前にも利用できる、本人向け認証継続endpointのexact allow-list。 */
    public static boolean isAuthenticationInfrastructure(String method, String uri) {
        if (method == null || uri == null) {
            return false;
        }
        method = method.toUpperCase(Locale.ROOT);
        if (("POST".equals(method) && uri.equals("/logout"))
                || ("GET".equals(method)
                && (uri.equals("/mfa/setup") || uri.equals("/mfa/challenge")
                || uri.equals("/security/settings")))) {
            return true;
        }
        if ("GET".equals(method)) {
            return uri.equals("/api/security/mfa/status") || uri.equals("/api/security/sessions")
                    || uri.equals("/api/security/activity");
        }
        if ("POST".equals(method)) {
            return uri.equals("/api/security/mfa/setup") || uri.equals("/api/security/mfa/enable")
                    || uri.equals("/api/security/mfa/verify")
                    || uri.equals("/api/security/mfa/recovery-codes")
                    || uri.equals("/api/security/step-up")
                    || uri.equals("/api/security/sessions/revoke-others")
                    || uri.equals("/api/security/sessions/revoke-all");
        }
        return "DELETE".equals(method) && uri.matches("/api/security/sessions/\\d+");
    }

    /**
     * NF-06取込センター。初回リリースで公開するrouteだけを完全一致で{@code import.metadata.manage}へ解決し、
     * それ以外（apply・restart・rollback・compensation等）はnullのまま返してMenuPermissionFilterで403にする
     * （B-NF06-3。route単位の閉鎖であり、role別のaction allow-listではない。action層はbaseline+denyのまま）。
     */
    private static String resolveImportCenterAction(String method, String uri) {
        boolean published = switch (method) {
            case "POST" -> "/api/import-center/uploads".equals(uri)
                    || "/api/import-center/sources".equals(uri)
                    || uri.matches("/api/import-center/jobs/[0-9]+/validations")
                    || uri.matches("/api/import-center/sources/[0-9]+/mappings");
            case "GET" -> uri.matches("/api/import-center/jobs/[0-9]+")
                    || uri.matches("/api/import-center/jobs/[0-9]+/(preview|error-export)")
                    || "/api/import-center/sources".equals(uri)
                    || uri.matches("/api/import-center/sources/[0-9]+/mappings");
            case "PUT" -> uri.matches("/api/import-center/sources/[0-9]+");
            default -> false;
        };
        return published ? "import.metadata.manage" : null;
    }

    private static boolean matchesPrefix(String uri, String prefix) {
        return uri.equals(prefix) || uri.startsWith(prefix + "/");
    }

    /** NF07 privacy の画面（{@code /privacy}）とAPI（{@code /api/privacy}）。パス区切り単位で照合する。 */
    public static boolean isPrivacyPath(String uri) {
        return uri != null && (matchesPrefix(uri, "/privacy") || matchesPrefix(uri, "/api/privacy"));
    }

    /** privacy配下でaction keyを返すmethod。これ以外（OPTIONS等）はnull。 */
    private static final java.util.Set<String> PRIVACY_METHODS =
            java.util.Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE");

    /**
     * privacy配下は、上の6 methodなら画面を含めどのsubpathでも null でない {@code privacy.*} を返す
     * （画面の null は action判定の素通し、{@code /api/**} の null は全員403になるため。privacy配下に留めれば
     * {@code privacy.*} の規則（privacy-admin だけ許可）がそのまま効く）。
     * それ以外のmethodは null を返す: {@code /api/privacy/**} は MenuPermissionFilter が拒否し、
     * {@code /privacy/**} は SecurityConfig が許可methodを6つに限って拒否する。
     */
    private static String resolvePrivacyAction(String method, String uri) {
        if (!PRIVACY_METHODS.contains(method)) {
            return null;
        }
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        if (!uri.startsWith("/api/")) {
            return action("privacy", method);
        }
        if (matchesPrefix(uri, "/api/privacy/policies")) {
            return read ? "privacy.policy.view" : "privacy.policy.manage";
        }
        if (matchesPrefix(uri, "/api/privacy/catalog")) {
            return read ? "privacy.catalog.view" : "privacy.catalog.manage";
        }
        if (matchesPrefix(uri, "/api/privacy/holds")) {
            if (uri.matches("/api/privacy/holds/[^/]+/release(/.*)?")) {
                return "privacy.hold.release";
            }
            return read ? "privacy.hold.view" : "privacy.hold.manage";
        }
        if (matchesPrefix(uri, "/api/privacy/dsar")) {
            // 開示packageとexportは、形（/package/**・/export・download・.pdf等）とmethodに関係なく専用actionにする。
            if (uri.matches("/api/privacy/dsar/(.+/)?(package|export)(/.*)?")
                    || isExportPath(uri) || isDownloadPath(uri)) {
                return "privacy.dsar.export";
            }
            if (uri.matches("/api/privacy/dsar/[^/]+/approve(/.*)?")) {
                return "privacy.dsar.approve";
            }
            return read ? "privacy.dsar.view" : "privacy.dsar.manage";
        }
        // /api/privacy 直下の未知subpath（将来の入口を含む）も privacy.* に留める。
        return action("privacy", method);
    }

    private static boolean isExportPath(String uri) {
        return uri.endsWith("/export")
                || uri.contains("/export-") || uri.endsWith("-export")
                || uri.contains("-export/");
    }

    private static boolean isDownloadPath(String uri) {
        return uri.endsWith("/download") || uri.contains("/download/")
                || uri.endsWith(".pdf") || uri.endsWith(".xlsx") || uri.endsWith(".csv")
                || uri.matches("/api/sales-orders/\\d+/documents/\\d+(/.*)?")
                || uri.matches("/api/acceptances/\\d+/document/download(/.*)?");
    }

    private static boolean isCrmCustomerPath(String uri) {
        return uri.matches("/api/customers/\\d+/(contacts|timeline)(/.*)?");
    }

    private static String action(String resource, String method) {
        return switch (method) {
            case "GET", "HEAD" -> resource + ".view";
            case "POST" -> resource + ".create";
            case "PUT", "PATCH" -> resource + ".update";
            case "DELETE" -> resource + ".delete";
            default -> null;
        };
    }

    private static String resolvePageAction(String method, String uri) {
        if (!("GET".equals(method) || "HEAD".equals(method))) {
            return null;
        }
        // NF-06取込センター画面（W3-12）。APIと同じ明示action（import.metadata.manage）へ解決する。
        // 画面は1枚だけで、配下の未知pathは解決しない（Springの404になる前にaction判定を素通しさせない）。
        if ("/import-center".equals(uri)) {
            return "import.metadata.manage";
        }
        String resource = switch (uri) {
            case "/dashboard" -> "dashboard";
            default -> pageResource(uri);
        };
        return resource == null ? null : resource + ".view";
    }

    private static String pageResource(String uri) {
        Map<String, String> pages = Map.ofEntries(
                Map.entry("/engineer", "engineer"),
                Map.entry("/customer", "customer"),
                Map.entry("/project", "project"),
                Map.entry("/proposal", "proposal"),
                Map.entry("/contract", "contract"),
                Map.entry("/invoice", "invoice"),
                Map.entry("/work-record", "work-record"),
                Map.entry("/approval", "approval"),
                Map.entry("/service-desk", "service-desk"),
                Map.entry("/customer-success", "customer-health"),
                Map.entry("/certification-learning-skill-gap", "certification-learning-gap"),
                Map.entry("/accounting", "accounting"),
                Map.entry("/integration-hub", "integration-hub"),
                Map.entry("/expenses", "expense-request"),
                Map.entry("/todo", "task"),
                Map.entry("/compliance", "compliance"),
                Map.entry("/management-reports", "management-report"),
                Map.entry("/system-config", "system-config"),
                Map.entry("/user", "user"),
                Map.entry("/organization", "organization"),
                Map.entry("/bp-company", "bp-company"),
                Map.entry("/quotation", "quotation"),
                Map.entry("/analytics", "analytics"),
                Map.entry("/ai", "ai"),
                Map.entry("/lifecycle", "lifecycle"),
                // 機能の開放（FE-RQ-012。V203 の m_menu feature-enablement と対）
                Map.entry("/feature-enablement", "feature-enablement"),
                // 休日の設定（V210 の m_menu work-calendar と対）
                Map.entry("/work-calendar", "work-calendar"),
                // 隔離中のファイル（V210 の m_menu file-quarantine と対）
                Map.entry("/file-quarantine", "file-quarantine"));
        return pages.entrySet().stream()
                .filter(entry -> uri.equals(entry.getKey()) || uri.startsWith(entry.getKey() + "/"))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }
}
