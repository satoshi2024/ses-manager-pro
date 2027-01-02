package com.ses.service.gl;

import com.ses.dto.gl.GlBankStatementDtos.AccountSettingRequest;
import com.ses.dto.gl.GlBankStatementDtos.AccountView;
import com.ses.dto.gl.GlBankStatementDtos.ExcludeRequest;
import com.ses.dto.gl.GlBankStatementDtos.ImportView;
import com.ses.dto.gl.GlBankStatementDtos.LineView;
import com.ses.dto.gl.GlBankStatementDtos.MatchAccountRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchExistingRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoicesRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchTransferRequest;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.dto.gl.GlBankStatementDtos.ReconciliationView;
import com.ses.dto.gl.GlBankStatementDtos.RuleSaveRequest;
import com.ses.dto.gl.GlBankStatementDtos.RuleView;
import com.ses.dto.gl.GlBankStatementDtos.UnlinkRequest;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/**
 * 銀行明細CSVの取込・対応づけ・残高照合（#1573）。
 *
 * <p>不変条件: 取込前の確認で1つでも違えば全部取り込まない。確定仕訳は直さない。
 * 自動仕訳が作れないときは業務を止めず「止まった一覧」へ出す（既存の仕組み）。
 * 金額・科目を推測で埋めず、候補を出して人が確定する。</p>
 */
public interface GlBankStatementService {

    String SRC_BANK_STATEMENT_LINE = "BANK_STATEMENT_LINE";

    /** 法人の口座一覧（残高・未処理件数つき）。 */
    List<AccountView> listAccounts(Long legalEntityId);

    /** 口座の店番号・入金取込元（freee/CSV）を設定する。 */
    AccountView updateAccountSetting(Long bankAccountId, AccountSettingRequest request);

    /** 取込前の確認。読み取った内容と候補を返し、何も保存しない。 */
    PreviewView preview(Long bankAccountId, MultipartFile file);

    /** 確認済みfileを取り込む（元fileを文書保管へ保存し、重なりを除いて明細を入れる）。 */
    ImportView importStatement(Long bankAccountId, MultipartFile file);

    List<ImportView> listImports(Long bankAccountId);

    record DownloadedOriginal(Resource resource, String originalName) {
    }

    /** 取り込んだ元のfileを同じ中身で落とす。 */
    DownloadedOriginal downloadOriginal(Long importId);

    /** 明細一覧（候補・対応づけつき）。 */
    List<LineView> listLines(Long bankAccountId, String status, LocalDate from, LocalDate to, int limit);

    /** 入金を請求書へ対応づける（既存 addPayment 経由。もう一度押しても増えない）。 */
    LineView matchInvoice(Long lineId, MatchInvoiceRequest request);

    /** 1 つの入金を複数の請求書・登録済みの入金へ分けて対応づける（#1858）。 */
    LineView matchInvoices(Long lineId, MatchInvoicesRequest request);

    /** 出金をBP支払・経費（複数可）へ対応づける。既に仕訳がある分はつなぐだけ。 */
    LineView matchPayments(Long lineId, MatchPaymentsRequest request);

    /** 科目を選んで仕訳にする。 */
    LineView matchAccount(Long lineId, MatchAccountRequest request);

    /** 口座間の振替として両方の明細を1つの仕訳にする。 */
    LineView matchTransfer(Long lineId, MatchTransferRequest request);

    /** 既存の入金行・確定仕訳へつなぐだけ（二重に仕訳や入金を作らない）。 */
    LineView matchExisting(Long lineId, MatchExistingRequest request);

    /** 対応づけ・対象外を解除し、明細を未処理へ戻す。 */
    LineView unlinkLine(Long lineId, UnlinkRequest request);

    /** 対象外にする（理由必須）。 */
    LineView excludeLine(Long lineId, ExcludeRequest request);

    List<RuleView> listRules(Long legalEntityId);

    RuleView saveRule(RuleSaveRequest request);

    void deleteRule(Long ruleId);

    /** 口座の残高照合（銀行残高と会計の預金残高、差の一覧つき）。 */
    ReconciliationView reconcile(Long bankAccountId, LocalDate asOf);
}
