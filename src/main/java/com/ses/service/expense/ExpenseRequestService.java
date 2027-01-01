package com.ses.service.expense;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * 経費申請サービス（T091 / engineer-self-service-portal-v2 B1）。
 * 状態機械: 下書き→申請中→承認済→会計連携済→支払済（design §6.3）。
 * 本人scopeは engineer-account link から解決し、リクエストのengineerIdを信用しない。
 * 承認は既存approval engine（requestType=expense.request、targetType=EXPENSE_REQUEST）へ委譲し、
 * 差戻し・競合は t_approval_request.status=returned/conflict をUIで導出する（leaveと同じ扱い）。
 */
public interface ExpenseRequestService {

    String CATEGORY_TRANSPORT = "交通費";
    String CATEGORY_REIMBURSEMENT = "立替経費";
    String CATEGORY_TRAINING = "研修費";

    /** 本人が指定できる科目allowlist（design §4）。任意の科目codeを受け付けない。 */
    Set<String> CATEGORIES = Set.of(CATEGORY_TRANSPORT, CATEGORY_REIMBURSEMENT, CATEGORY_TRAINING);

    String STATUS_DRAFT = "下書き";
    String STATUS_APPLIED = "申請中";
    String STATUS_APPROVED = "承認済";
    String STATUS_ACCOUNTING_SENT = "会計連携済";
    String STATUS_PAID = "支払済";

    /** 下書き作成/更新の入力。 */
    record ExpenseDraftCommand(LocalDate expenseDate, String category, BigDecimal amount,
                               Long customerId, Long projectId, String description,
                               String counterpartyName, String invoiceRegNo,
                               Integer hasInvoiceReg, String ledgerOnlyReason) {
        /** 会計情報追加前の呼び出し互換（#1572）。 */
        public ExpenseDraftCommand(LocalDate expenseDate, String category, BigDecimal amount,
                                   Long customerId, Long projectId, String description) {
            this(expenseDate, category, amount, customerId, projectId, description,
                    null, null, null, null);
        }
    }

    /** 承認の結果。actionは APPROVE / REJECT / RETURN。 */
    record ApprovalDecision(String action, String approverName, LocalDateTime actedAt, String comment) {
    }

    /** 一覧・詳細のレスポンス。approvalStatusはapproval engineのstatusを導出した値。 */
    record ExpenseRequestDto(
            Long id, String expenseNo, LocalDate expenseDate, String category, BigDecimal amount,
            Long customerId, Long projectId, String description, Long receiptDocumentId,
            Integer receiptVersionNo, Integer version,
            String status, Long approvalRequestId, String approvalStatus,
            LocalDateTime paidAt, LocalDateTime createdAt, Long engineerId, String engineerName,
            String customerName, String projectName,
            /** 却下・差戻しの理由（承認コメント）。承認statusがrejected/returnedのときだけ入る（#734）。 */
            String approvalComment,
            /** 学習計画が正本の費用か。本人画面の取下げ・編集ボタンを出さない判定に使う（#852）。 */
            boolean learningPlanManaged,
            /** 同じ領収書ファイル（SHA-256一致）が使われている他の経費の件数（#1137。警告用で申請は止めない）。 */
            int receiptDuplicateCount,
            /** 今の閲覧者が承認詳細を開けるか（管理画面のリンク表示用。#1506）。本人画面では常にfalse。 */
            boolean approvalViewable,
            /** 支払先（店・会社名。#1572）。 */
            String counterpartyName,
            /** 領収書の登録番号（T+13桁。#1572）。 */
            String invoiceRegNo,
            /** 領収書にT番号があるか（1=あり, 0=なし, null=不明。#1572）。 */
            Integer hasInvoiceReg,
            /** 税区分（#1572）。 */
            String taxCode,
            /** 消費税額（#1572）。 */
            BigDecimal taxAmount,
            /** 帳簿のみ特例理由（#1572）。 */
            String ledgerOnlyReason,
            /** 確定勘定科目コード（#1572）。 */
            String expenseAccountCode,
            /** 支払日（#1572）。 */
            LocalDate paidDate,
            /** 支払元銀行口座ID（#1572）。 */
            Long paidBankAccountId,
            /** 今の申請に対する最新の承認・却下・差戻し（#1593）。まだ無ければnull。 */
            ApprovalDecision approvalDecision,
            /** 代行申請の代行者（#1757）。本人申請はnull。 */
            Long proxyUserId,
            /** 代行者の氏名（#1757）。 */
            String proxyUserName) {

        /** 会計情報追加前の組み立て互換（#1572）。 */
        public ExpenseRequestDto(Long id, String expenseNo, LocalDate expenseDate, String category,
                                 BigDecimal amount, Long customerId, Long projectId, String description,
                                 Long receiptDocumentId, Integer receiptVersionNo, Integer version,
                                 String status, Long approvalRequestId, String approvalStatus,
                                 LocalDateTime paidAt, LocalDateTime createdAt, Long engineerId,
                                 String engineerName, String customerName, String projectName,
                                 String approvalComment, boolean learningPlanManaged,
                                 int receiptDuplicateCount, boolean approvalViewable) {
            this(id, expenseNo, expenseDate, category, amount, customerId, projectId, description,
                    receiptDocumentId, receiptVersionNo, version, status, approvalRequestId, approvalStatus,
                    paidAt, createdAt, engineerId, engineerName, customerName, projectName,
                    approvalComment, learningPlanManaged, receiptDuplicateCount, approvalViewable,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }

        /** 関連顧客・案件名を持たない従来の組み立て（#395 で名前を追加する前の呼び出し互換）。 */
        public ExpenseRequestDto(Long id, String expenseNo, LocalDate expenseDate, String category,
                                 BigDecimal amount, Long customerId, Long projectId, String description,
                                 Long receiptDocumentId, Integer receiptVersionNo, Integer version,
                                 String status, Long approvalRequestId, String approvalStatus,
                                 LocalDateTime paidAt, LocalDateTime createdAt, Long engineerId,
                                 String engineerName) {
            this(id, expenseNo, expenseDate, category, amount, customerId, projectId, description,
                    receiptDocumentId, receiptVersionNo, version, status, approvalRequestId, approvalStatus,
                    paidAt, createdAt, engineerId, engineerName, null, null, null, false, 0, false,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }

        /** 却下・差戻し理由を持たない従来の組み立て（#734で追加する前の呼び出し互換）。 */
        public ExpenseRequestDto(Long id, String expenseNo, LocalDate expenseDate, String category,
                                 BigDecimal amount, Long customerId, Long projectId, String description,
                                 Long receiptDocumentId, Integer receiptVersionNo, Integer version,
                                 String status, Long approvalRequestId, String approvalStatus,
                                 LocalDateTime paidAt, LocalDateTime createdAt, Long engineerId,
                                 String engineerName, String customerName, String projectName) {
            this(id, expenseNo, expenseDate, category, amount, customerId, projectId, description,
                    receiptDocumentId, receiptVersionNo, version, status, approvalRequestId, approvalStatus,
                    paidAt, createdAt, engineerId, engineerName, customerName, projectName, null, false, 0, false,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    /** 領収書ダウンロード結果。 */
    record ReceiptDownload(InputStream stream, String contentType, String originalName) {
    }

    // ----------------------------------------------------------------
    // 本人（/api/my/expenses。engineerIdはcontrollerがlink解決した本人ID）
    // ----------------------------------------------------------------

    Page<ExpenseRequestDto> pageForEngineer(Long engineerId, String status, long current, long size);

    ExpenseRequestDto createDraft(Long engineerId, ExpenseDraftCommand command);

    /**
     * 学習計画の予定費用（開始日が未来になり得る研修費）専用の下書き作成（#640）。
     * 本人の経費申請（{@link #createDraft}）は未来の経費日を拒否するが、計画費用は
     * 予定日で申請するのが正しいため入口を分ける。金額上限は同じ。
     */
    ExpenseRequestDto createPlannedDraft(Long engineerId, ExpenseDraftCommand command);

    /**
     * 本人編集。下書きは下書きのまま、却下・取下げは下書きへ戻す（#645）。
     * 差戻し（returned）は申請中・承認申請との紐付けを保ったまま内容だけ直し、
     * 再申請でsnapshotを再生成させる（#1136）。学習計画費用は編集できない。
     */
    ExpenseRequestDto updateDraft(Long engineerId, Long id, ExpenseDraftCommand command);

    /** 下書きの削除（論理削除。領収書は文書台帳のため残す）。 */
    void deleteDraft(Long engineerId, Long id);

    /**
     * 下書き→申請中。expense_noをEX-{id}で採番し（null時のみ）、
     * approval engineへ申請を作成して approval_request_id を記録する。同一transaction。
     * 領収書は全科目必須（#735の仕様判断。科目による例外は設けない）。
     * 学習計画の予定費用（{@link #submitPlanned}）は申請時点で領収書が存在し得ないため対象外。
     */
    ExpenseRequestDto submit(Long engineerId, Long id);

    /** {@link #createPlannedDraft} で作った予定費用の申請（未来日を許す。#640）。 */
    ExpenseRequestDto submitPlanned(Long engineerId, Long id);

    /** 差戻し/競合（approval status=returned/conflict）からの再申請。 */
    ExpenseRequestDto resubmit(Long engineerId, Long id);

    /**
     * 本人の取下げ（#852）。申請中（approval status=in_review）・差戻し（returned）の
     * 承認申請を approval engine の withdraw へ委譲する。経費本体のstatusは申請中のまま
     * approvalStatus=withdrawn で表示され、編集で下書きへ戻して出し直せる（#645）。
     * 二重取下げは409、承認済・却下・競合・下書きは400。
     */
    ExpenseRequestDto withdraw(Long engineerId, Long id, String comment);

    /** 領収書を文書台帳（documentType=RECEIPT）へ登録しreceipt_document_idへ記録する。承認済以降は拒否。 */
    ExpenseRequestDto attachReceipt(Long engineerId, Long id, String originalName, String contentType,
                                    InputStream content);

    /** 本人の領収書ダウンロード。所有チェック後にscan=CLEANの最新版を開く。 */
    ReceiptDownload downloadReceipt(Long engineerId, Long id);

    // ----------------------------------------------------------------
    // 管理（/api/expense-requests。管理者=全件、マネージャー=組織scope配下）
    // ----------------------------------------------------------------

    Page<ExpenseRequestDto> pageManagement(String engineerName, String status, long current, long size);

    ExpenseRequestDto detailManagement(Long id);

    /** training serviceが実費statusを確認するための正本取得。金額を別管理しない。 */
    com.ses.entity.ExpenseRequest getEntity(Long id);

    // ----------------------------------------------------------------
    // 代行申請（#1757。管理者・HRが対象要員を指定する。申請者は対象者本人）
    // ----------------------------------------------------------------

    /** 代行下書き作成。HRは担当法人内の要員だけを対象にできる。 */
    ExpenseRequestDto createDraftOnBehalf(Long engineerId, ExpenseDraftCommand command);

    /** 代行下書きの提出。代行者本人だけが提出でき、代行者は自己承認できない。 */
    ExpenseRequestDto submitOnBehalf(Long id);

    /**
     * 自分が代行した下書きの一覧（#1757中1）。再読み込み後も下書きへ戻れるよう、
     * 代行者本人の下書きだけを返す。他人の代行下書きは含めない。
     */
    default java.util.List<ExpenseRequestDto> listMyProxyDrafts() {
        return java.util.List.of();
    }

    /**
     * 自分が代行した下書き・差戻し・却下・取下げの一覧（PR #1785 再レビュー中2）。
     * 代行者本人が画面から直して再申請できるものだけを返す。他人の代行申請は含めない。
     */
    default java.util.List<ExpenseRequestDto> listMyProxyApplications() {
        return java.util.List.of();
    }

    /** 代行下書きへの領収書添付。代行者本人だけが行える。 */
    ExpenseRequestDto attachReceiptOnBehalf(Long id, String originalName, String contentType,
                                            InputStream content);

    /**
     * 代行した経費の修正（下書き・差戻し等）。代行者本人だけが行える（PR #1785 review 高3）。
     * engineerId は画面が対象として送った要員で、下書きの要員と違えば400で拒否する
     * （別の要員の内容を最初の要員の名義で提出させない。再レビュー高3）。
     */
    ExpenseRequestDto updateDraftOnBehalf(Long id, Long engineerId, ExpenseDraftCommand command);

    /** 代行した経費の取下げ。代行者本人だけが行える（PR #1785 review 高3）。 */
    ExpenseRequestDto withdrawOnBehalf(Long id, String comment);

    /** 代行した経費の差戻し再申請。代行者本人だけが行える（PR #1785 review 高3）。 */
    ExpenseRequestDto resubmitOnBehalf(Long id);

    /** 会計連携済→支払済（状態CAS）。支払い通知EXPENSE_PAIDを本人へ発行する。 */
    ExpenseRequestDto markPaid(Long id);

    /** 支払日・支払元口座を指定して支払済にする（#1572）。 */
    default ExpenseRequestDto markPaid(Long id, LocalDate paidDate, Long bankAccountId) {
        return markPaid(id);
    }
}
