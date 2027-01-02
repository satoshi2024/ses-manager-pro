package com.ses.common.exception;

import com.ses.common.util.LogRedaction;

import java.util.Map;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;

/**
 * API応答と連携ジョブ永続化で使用できるエラー文言の allow-list。
 * 例外の getMessage() は診断用の内部値であり、利用者向け・DB保存用には使用しない。
 */
public final class SafeErrorPolicy {

    public static final String SYSTEM_ERROR_KEY = "error.system.unexpected";
    public static final String DEFAULT_BUSINESS_MESSAGE = "入力内容を確認してください。";
    public static final String DEFAULT_SYSTEM_MESSAGE = "システムエラーが発生しました。";

    private static final Pattern MESSAGE_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,127}");
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    /**
     * AIモデル不可（#661）の差し込み値だけに許可するmodel ID。管理者が直す場所
     * （{@code ai.model}）が分かるようmodel名自体は出すが、空白・制御文字・記号を含む
     * 設定値や長すぎる値は通さない（provider側の {@code safeModelId} と同じ文字集合。
     * {@code "-"} はproviderが想定外の値を伏せたときの表示）。
     */
    public static final String AI_MODEL_UNAVAILABLE_KEY = "error.ai.modelUnavailable";
    private static final Pattern AI_MODEL_ID =
            Pattern.compile("-|[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");

    /**
     * 労働条件通知書PDFの出力不可文字エラー（#1499）の差し込み値。
     * 空白区切りの単一Unicodeコードポイント列（最大20文字）だけを通し、
     * 制御文字・不可視書式文字・HTML/メール記号を含む自由文字列は通さない。
     */
    public static final String UNSUPPORTED_CHARACTERS_KEY =
            "laborNotice.error.unsupportedCharacters";
    private static final int MAX_UNSUPPORTED_CHAR_TOKENS = 20;
    private static final int MAX_UNSUPPORTED_CHAR_ARG_LENGTH = 60;

    private static final Set<String> ALLOWED_MESSAGE_KEYS = loadAllowedMessageKeys();

    /**
     * 差し込み値が状態名・ステージ名であることが文言定義から決まっているkey（#246）。
     * これらのkeyに限り、既知の状態語彙（KNOWN_STATUS_VALUES）に一致する文字列引数だけを通す。
     * 一般の文字列引数（氏名・コード・自由入力）は従来どおり「入力値」に置き換える。
     */
    /**
     * システム設定の項目別の検証メッセージ（#545）。差し込み値はスキーマ検証を通った設定キーと、
     * サーバー側の定義から作る許容値・範囲だけなので、識別子として安全な文字だけで構成される文字列に限り通す。
     */
    private static final String CONFIG_ARG_MESSAGE_KEY_PREFIX = "error.config.invalidValue.";
    private static final java.util.regex.Pattern CONFIG_ARG_VALUE =
            java.util.regex.Pattern.compile("[\\p{L}\\p{N}_.\\-/ ]{1,200}");

    private static final Set<String> STATUS_ARG_MESSAGE_KEYS = Set.of(
            "error.invoice.statusTransitionInvalid", "error.proposal.statusTransitionInvalid",
            "error.contract.statusTransitionInvalid", "error.quotation.statusTransitionInvalid",
            "error.workRecord.statusTransitionInvalid", "error.opportunity.statusTransitionInvalid",
            "error.order.statusTransitionInvalid", "error.order.notEditable",
            "error.order.conditionDiffApprovalNotReady",
            "error.order.deleteNotAllowed", "error.order.contractNotAllowed", "error.order.ackNotAllowed",
            "error.acceptance.statusTransitionInvalid", "error.attendance.invalidTransition",
            "error.leave.invalidTransition", "error.staffing.invalidTransition",
            "error.expense.invalidTransition", "error.changeRequest.invalidTransition",
            "error.oneOnOne.invalidTransition", "error.survey.invalidTransition",
            "error.crm.leadStatusTransitionInvalid", "error.interview.invalidTransition",
            // 面談メール種類と状態の食い違い（#1388）。引数は面談の状態codeと、
            // 検証済みのメール種類（INVITE/CHANGE/CANCEL）だけ。
            "error.interview.mailKindStatusMismatch",
            // 銀行明細CSV（#1573）。BP支払・経費の状態値。
            "error.gl.bank.bpPaymentStatusInvalid", "error.gl.bank.expenseStatusInvalid");

    /**
     * 差し込みを許可する既知の状態語彙。文字種・長さだけで判定すると、利用者が送った
     * 新状態（newStatus等）に氏名や任意の漢字・かな文字列を入れても通ってしまうため、
     * 実在する状態値との照合で通す。値は StatusConstants と、上記22keyを投げる各サービスの
     * 状態定数・リテラルから収集した。新しい状態値を追加したらここにも追加すること
     * （漏れても「入力値」に置き換わるだけで、情報は漏れない）。
     */
    private static final Set<String> KNOWN_STATUS_VALUES = Set.of(
            // StatusConstants（エンジニア・案件・提案・契約・候補者・注文・勤怠）
            "稼動中", "退場予定", "Bench", "提案中", "募集中", "選考中", "充足", "クローズ",
            "書類選考中", "一次面接", "二次面接", "結果待ち", "成約", "見送り",
            "準備中", "終了", "解約",
            "応募受付", "書類選考", "一次面談", "最終面談", "内定", "内定辞退", "入社", "不採用",
            "下書き", "受領確認", "注文請提出", "契約化", "完了", "取消",
            // サーバ固定の操作ラベル（状態遷移の到達先として差し込む。#1245・#1246）
            "条件差分承認", "承認申請",
            "入力中", "提出済", "差戻し", "確定", "検収済", "未提出",
            // 請求・見積・商談・提案
            "一部入金", "入金済", "支払済", "未払", "未消込", "未送付", "送付済", "発行済", "一部返還", "返還済",
            "受注", "失注", "交渉", "提案準備", "要件確認", "見積提出", "見込", "新規",
            // 勤怠・休暇・経費・変更申請・1on1・配賦
            "承認済", "取消済", "締め済", "申請中", "会計連携済", "反映済", "取下げ", "却下",
            "申請", "日程確定", "実施済", "破棄", "未対応", "対応中", "転換済",
            // サーベイ（英語コード）
            "DRAFT", "ACTIVE", "CLOSED",
            // 面談（英語コード。表示文言は interview.status.<code>、RESCHEDULE は状態でなく
            // 日程変更の到達先ラベルとして InterviewServiceImpl が差し込む）
            "ADJUSTING", "CONFIRMED", "DONE", "CANCELLED", "NO_SHOW", "RESCHEDULE",
            // 面談メールの種類（#1388。mailKind() で検証済みの3値だけ）
            "INVITE", "CHANGE", "CANCEL");

    /**
     * 差し込み値が許可拡張子の一覧であることが文言定義から決まっているkey（#548）。
     * これらのkeyに限り、サーバが固定で持つ許可拡張子の表示（KNOWN_EXTENSION_LABELS）に一致する文字列引数だけを通す。
     */
    private static final Set<String> EXTENSION_ARG_MESSAGE_KEYS = Set.of("error.file.extensionInvalid");

    /** 経費の領収書添付で許可する拡張子の表示（ExpenseRequestServiceImpl が差し込む固定値）。 */
    public static final String RECEIPT_EXTENSIONS_LABEL = "pdf, png, jpg, jpeg";

    /**
     * 差し込みを許可する許可拡張子の表示。FileKind の宣言から作る固定値だけで、利用者の入力は含まない
     * （一致しない文字列は従来どおり「入力値」に置き換わる）。
     */
    private static final Set<String> KNOWN_EXTENSION_LABELS = java.util.stream.Stream.concat(
            java.util.Arrays.stream(com.ses.common.enums.FileKind.values())
                    .map(com.ses.common.enums.FileKind::allowedExtensionsLabel),
            java.util.stream.Stream.of(RECEIPT_EXTENSIONS_LABEL))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    /**
     * 取込CSVの形式エラー（#672）。差し込み値は {@code ImportCsvErrorMessages} が作る
     * 列名・行番号・列数だけだが、列名は利用者のファイル由来なのでkey別に形を限る。
     * 行番号・列数のkeyは数字だけ、列名のkeyは64文字以内の文字・数字・一般的な見出し記号
     * だけを通す（日本語の見出しは通し、{@code @} を含むメール形式・8桁以上の数字列
     * （電話・口座番号の類）・制御文字・長すぎる値は「入力値」に倒す）。
     * 列名は parser 側でも制御文字除去・64文字切り詰め済みで、ここは最後の防線。
     */
    private static final Set<String> IMPORT_CSV_NUMBER_ARG_KEYS = Set.of(
            "error.import.csv.columnCountMismatch", "error.import.csv.structure",
            "error.import.mappingHeaderMismatch");
    private static final Set<String> IMPORT_CSV_HEADER_ARG_KEYS = Set.of(
            "error.import.csv.unknownHeader", "error.import.csv.missingRequiredHeader",
            "error.import.csv.duplicateHeader",
            // 健康診断CSV（#1374）と健診項目コード（#1357）。列名・項目コードだけを通す。
            "error.health.csvUnknownColumnDetail", "error.health.csvFindingInvalid",
            "error.health.csvFindingWithoutDone", "error.health.csvDoneInvalid",
            "error.health.csvMissingColumnDetail", "error.health.csvColumnValueInvalid",
            "error.health.itemNotValidOnDate");

    /**
     * BP発注コンプライアンスの拒否（#723）。差し込み値は不足項目の finding code 列
     * （サーバ固定の語彙）だけで、利用者入力は含まない。表示時に code を
     * {@code error.contract.bpCompliance.finding.<code>} の項目名へ利用者の言語で
     * 解決する。未知の code は項目名にせず落とす（生の文字列は通さない）。
     * code の正本は BpComplianceServiceImpl。
     */
    private static final Set<String> BP_COMPLIANCE_ARG_KEYS = Set.of(
            "error.contract.bpComplianceFailed", "error.contract.bpComplianceEditFailed",
            "error.bpOrder.complianceBlocked");
    private static final Set<String> KNOWN_BP_COMPLIANCE_FINDING_CODES = Set.of(
            "MISSING_BP_AFFILIATION", "BP_AFFILIATION_NOT_EFFECTIVE", "INVALID_BP_COMPANY", "UNCHECKED_COMPLIANCE_APPLICABILITY", "MISSING_CONTRACT",
            "MISSING_CONTRACT_DATE", "MISSING_SERVICE_PERIOD", "MISSING_JOB_DESCRIPTION",
            "MISSING_WORK_LOCATION", "MISSING_INSPECTION_DUE_DATE", "MISSING_PAYMENT_METHOD",
            "MISSING_REMUNERATION", "VAGUE_PAYMENT_DAY", "MISSING_TERMS",
            "MISSING_PAYMENT_DUE_DATE", "EXCEEDS_MAX_PAYMENT_DAYS", "FEE_BEARER_PAYEE_WARNING",
            "BP_COMPANY_SUSPENDED");
    /**
     * 派遣労働者の雇用条件未登録（#1021）。差し込み値は不足項目 code 列
     * （サーバ固定の語彙）だけで、利用者入力は含まない。表示時に code を
     * {@code contract.compliance.missingWorkerEmployment.field.<code>} の項目名へ解決する。
     * 未知の code は項目名にせず落とす。code の正本は WorkerSnapshotAssembler。
     */
    private static final Set<String> KNOWN_WORKER_EMPLOYMENT_FIELD_CODES = Set.of(
            "WORKER_NAME", "GENDER", "DISPATCH_START", "BIRTH_DATE", "EMPLOYMENT",
            "EMPLOYMENT_TERM_TYPE", "EMPLOYMENT_START_DATE", "EMPLOYMENT_END_DATE",
            "EMPLOYER_NAME");
    /** 待遇明示書の必須項目不足（#1026）。code の正本は ComplianceDocumentServiceImpl。 */
    private static final Set<String> KNOWN_TREATMENT_STATEMENT_FIELD_CODES = Set.of(
            "WORKER_NAME", "EMPLOYER_NAME", "SALARY_RAISE", "RETIREMENT_ALLOWANCE", "BONUS",
            "AGREEMENT_TARGET", "AGREEMENT_VALID_TO", "COMPLAINT_HANDLING", "EXPLANATION_CONTACT",
            "TREATMENT_SCHEME", "WAGE_DETERMINATION", "LEAVE");
    /** 不足項目 code 列を {@code <key>.field.<code>} の項目名へ解決する key と、その既知 code。 */
    private static final java.util.Map<String, Set<String>> MISSING_FIELD_CODES_BY_KEY = java.util.Map.of(
            "contract.compliance.missingWorkerEmployment", KNOWN_WORKER_EMPLOYMENT_FIELD_CODES,
            "contract.compliance.missingTreatmentStatementItems", KNOWN_TREATMENT_STATEMENT_FIELD_CODES,
            "contract.compliance.missingWorkplaceLimitationNotice", Set.of("WORKPLACE_LIMITATION_NOTICE"));
    /**
     * 契約書テンプレートの差し込み項目エラー（#829）。差し込み値は項目key列
     * （サーバ固定のカタログ語彙）だけで、利用者入力は含まない。表示時に key を
     * {@code contractTemplate.field.<key>} の項目名へ利用者の言語で解決する。
     * 未知の key は項目名にせず落とす（生の文字列は通さない）。
     * key の正本は ContractTemplateFields。
     */
    private static final Set<String> CONTRACT_TEMPLATE_FIELD_ARG_KEYS = Set.of(
            "error.contractTemplate.missingFields",
            "error.contractTemplate.fieldNotAllowedForAudience",
            "error.contractTemplate.unknownField");
    /**
     * 労働条件通知書の必須不足・派遣雇用条件との食い違い（#1257・#1258）。
     * 差し込み値は台帳の項目code列（サーバ固定の語彙）だけで、利用者入力や
     * 台帳の値は含まない。既知codeだけの列に限り通し、未知の語が混ざれば
     * 従来どおり「入力値」に倒す。codeの正本は LaborNoticeServiceImpl。
     */
    private static final Set<String> LABOR_CONDITION_FIELD_ARG_KEYS = Set.of(
            "laborNotice.error.missingFields", "laborNotice.error.dispatchDifference",
            // 労働条件台帳の確定時の必須不足（LaborConditionServiceImpl）。code は同じ台帳の項目code
            "laborCondition.error.missingFields",
            // 労働条件台帳の値域エラー（#1335）。差し込み値は項目code1つだけ
            "laborCondition.error.invalidValue");
    private static final Set<String> KNOWN_LABOR_CONDITION_FIELD_CODES = Set.of(
            "bonusFlag", "breakMinutes", "consultationContactDetail", "continuousStartDate", "contractConclusionDate", "contractEndDate", "contractStartDate", "conversionConditionChangeFlag", "conversionOpportunityDetail", "deductionFlag", "dismissalGroundsDetail", "employmentInsuranceDetail", "explanationRequestContactDetail", "holidaysDetail", "jobInitial", "jobScope", "leaveDetail", "overtimeFlag", "overtimePremiumRate", "renewalCriteria", "renewalLimitType", "renewalLimitValue", "renewalType", "resignationNoticeDays", "retirementAllowanceFlag", "retirementDetail", "salaryRaiseFlag", "socialInsuranceDetail", "termType", "wageAmount", "wageClosingDay", "wagePaymentDay", "wagePaymentMethod", "wageType", "weeklyScheduledHours", "workEndTime", "workRulesLocation", "workStartTime", "workStyle", "workplaceInitial", "workplaceScope",
            // #1335 の値域エラーで出す項目（ラベルは laborCondition.<code>）
            "allowanceAmount", "allowanceFixedOvertimeHours", "holidayPremiumRate",
            "lateNightPremiumRate", "retirementAge", "specialExceptionType");

    /**
     * 長さ超過（error.validation.fieldTooLong）の項目名。差し込み値は画面のラベルの
     * message key（サーバ固定の語彙）だけで、利用者入力は含まない。表示時に項目名へ
     * 利用者の言語で解決し、内部のfield名（vendorName等）を出さない。未知のkeyは
     * 項目名にせず「入力値」に倒す。keyの正本は HealthServiceImpl の
     * requireFieldMaxLength と LaborConditionServiceImpl の requireTemplateMaxLength。
     */
    private static final Set<String> KNOWN_FIELD_LABEL_KEYS = Set.of(
            // 健康管理（事業場・健診・面接指導・ストレスチェック・集団分析）
            "health.field.name", "health.field.address", "health.field.industry",
            "health.field.physician", "health.field.physicianAffiliation", "health.field.referral",
            "health.field.status", "health.field.checkupType", "health.field.restrictionNote",
            "health.field.doctorOpinion", "health.field.measure", "health.field.item",
            "health.field.triggerType", "health.field.opinionMethod", "health.field.vendor",
            "health.field.implementer", "health.field.qualification", "health.field.resultCustodian",
            "health.field.groupName", "health.field.improvementNote",
            "health.field.workerName", "health.override.Checkup", "health.override.Stress",
            "health.override.Specific", "health.override.reason",
            // 労働条件の法人ひな型
            "laborTemplate.name", "laborCondition.wageClosingDay", "laborCondition.wagePaymentDay",
            "laborCondition.wagePaymentMethod", "laborCondition.holidaysDetail",
            "laborCondition.leaveDetail", "laborCondition.retirementDetail",
            "laborCondition.continuedEmploymentDetail", "laborCondition.dismissalGroundsDetail",
            "laborCondition.consultationContactDetail",
            "laborCondition.explanationRequestContactDetail", "laborCondition.workRulesLocation",
            "laborCondition.socialInsuranceDetail", "laborCondition.employmentInsuranceDetail");

    private static final Pattern IMPORT_CSV_NUMBER = Pattern.compile("[0-9]{1,10}");
    private static final Pattern IMPORT_CSV_HEADER =
            Pattern.compile("[\\p{L}\\p{N}\\p{M}_.:\\-/()（）・ ]{1,64}");
    private static final Pattern LONG_DIGIT_RUN = Pattern.compile(".*[0-9]{8,}.*", Pattern.DOTALL);

    /**
     * 対象月の差し込み値（#742）。{@code yyyy-MM} 単体、または {@code ", "} でつないだ一覧
     * （解約拒否の対象月一覧など、サーバが実績月から作る値）だけを通す。月文字列自体は
     * 個人情報ではなく、形が固定されているためkeyを限定しない。件数は10年分（120か月）まで。
     */
    private static final Pattern YEAR_MONTH_LIST = Pattern.compile(
            "[0-9]{4}-(?:0[1-9]|1[0-2])(?:, [0-9]{4}-(?:0[1-9]|1[0-2])){0,119}");

    /**
     * ポータル利用規約の版番号（#846）。差し込み値はサーバ側の設定値
     * （{@code portal.terms.current-version}）で、発行時に数字のみへ制限されている。
     * これらのkeyに限り数字だけの文字列を通し、最新版番号が「入力値」に化けないようにする。
     */
    private static final Set<String> TERMS_VERSION_ARG_KEYS = Set.of(
            "error.portal.terms.versionMismatch",
            "error.portal.admin.termsVersionNotNewer");
    /**
     * 所属BP未設定の拒否（#984）。どの要員を直せばよいか分かるよう、対象契約の要員名（サーバがDBから
     * 読んだ値。契約を操作できる利用者にだけ返る）を差し込む。氏名に使う文字・100文字以内だけを通し、
     * それ以外（メール形式・長い数字列など）は「入力値」に倒す。
     */
    private static final Set<String> ENGINEER_NAME_ARG_KEYS = Set.of(
            "error.bpOrder.noBpAffiliation", "error.bpPayment.noBpAffiliation",
            "error.bpOrder.noBpAffiliationAsOf", "error.bpPayment.noBpAffiliationForMonth");
    private static final Pattern ENGINEER_NAME = Pattern.compile("[\\p{L}\\p{N}\\p{M}.\\-・'’ \u3000]{1,100}");
    private static final Pattern TERMS_VERSION = Pattern.compile("[0-9]{1,10}");

    /**
     * keyごとに、差し込み値の形を決めて通すもの（#1267）。形を決めないと、契約番号や課題名など
     * 利用者が次に何を直すかの手掛かりまで「入力値」になる。値はサーバーがDBや固定の語彙から
     * 作るものだけを載せ、利用者が送った自由な文字列をそのまま返すkeyは載せない。
     * 新しいkeyで文字列を差し込むときはここへ足す（SafeErrorPolicyArgumentLedgerTest が漏れを止める）。
     */
    private static final Pattern ARG_CODE_LIST = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9_.:\\-]{0,99}(?:, ?[A-Za-z0-9][A-Za-z0-9_.:\\-]{0,99}){0,49}");
    /** 契約番号・請求書番号・案件番号。番号が無いときの「-」と、書式設定で使える日本語も通す。 */
    private static final Pattern ARG_DOCUMENT_NO_LIST = Pattern.compile(
            "-|[\\p{L}\\p{N}][\\p{L}\\p{N}_./#\\-]{0,63}(?:, [\\p{L}\\p{N}][\\p{L}\\p{N}_./#\\-]{0,63}){0,99}");
    private static final Pattern ARG_LINE_LIST = Pattern.compile("[0-9]{1,6}(?:, ?[0-9]{1,6}){0,199}(?:[ ,、]*(?:…|\\.\\.\\.))?");
    private static final Pattern ARG_DATE_RANGE = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}(?:〜[0-9]{4}-[0-9]{2}-[0-9]{2})?");
    private static final Pattern ARG_DECIMAL = Pattern.compile("-?[0-9]{1,12}(?:\\.[0-9]{1,6})?");
    /** 画面で管理者が付けた名前（課題名・設問）や固定の説明。メールアドレス・長い数字列・改行は通さない。 */
    private static final Pattern ARG_LABEL = Pattern.compile("(?!.*[0-9]{8,})[^\\p{Cntrl}@<>]{1,500}");
    private static final Pattern ARG_VARIABLE_LIST = Pattern.compile(
            "\\{?[\\p{L}\\p{N}_.]{1,64}}?(?:, \\{?[\\p{L}\\p{N}_.]{1,64}}?){0,49}");
    private static final Pattern ARG_YEN = Pattern.compile("-?[0-9]{1,18}");
    private static final Pattern ARG_BANK_DIGITS = Pattern.compile("-|[0-9]{1,10}");
    private static final Pattern ARG_BANK_PARSE_LIST = Pattern.compile(
            "[0-9]{1,7}:[A-Z0-9_]{1,40}(?:,[0-9]{1,7}:[A-Z0-9_]{1,40}){0,9}");
    private static final Pattern ARG_BANK_PARSE_ITEM = Pattern.compile("^([0-9]{1,7}):([A-Z0-9_]{1,40})$");
    private static final Set<String> KNOWN_BANK_PARSE_REASON_CODES = Set.of(
            "ENCODING", "EMPTY", "UNKNOWN_FORMAT", "TOO_MANY_ROWS", "NO_OPENING_BALANCE",
            "COLUMN_COUNT", "ACCOUNT_MIXED", "PERIOD_MIXED", "BALANCE_MISSING",
            "OPENING_ROW_POSITION", "OPENING_ROW_AMOUNT", "BOTH_DIRECTIONS", "AMOUNT_MISSING",
            "AMOUNT_NOT_POSITIVE", "BALANCE_DISCONTINUITY", "PERIOD_INVALID", "ACCOUNT_MISSING",
            "ACCOUNT_TYPE", "PERIOD_DATE", "TX_DATE", "TX_DATE_OUT_OF_PERIOD", "AMOUNT_FORMAT");
    private static final Map<String, java.util.List<Pattern>> SHAPED_ARGS_BY_KEY = Map.ofEntries(
            // BP会社を削除できない理由（#1753）。固定文言の記録名と件数を並べたもの。
            Map.entry("error.bpCompany.deleteHasReferences", java.util.List.of(ARG_LABEL)),
            // 差し戻されたまま残っている申請の番号（#1751。AR-番号）。
            Map.entry("error.contract.requestReturned", java.util.List.of(ARG_DOCUMENT_NO_LIST)),
            // 銀行明細CSV（#1573）。数値・日付・コード・行番号:理由コードのみ。
            Map.entry("error.gl.bank.accountMismatch", java.util.List.of(ARG_BANK_DIGITS, ARG_BANK_DIGITS)),
            Map.entry("error.gl.bank.amountMismatch", java.util.List.of(ARG_YEN, ARG_YEN, ARG_YEN)),
            // 入金の分割と手数料の上限（#1856 / #1858）。円の数値だけ。
            Map.entry("error.gl.bank.feeOverLimit", java.util.List.of(ARG_YEN)),
            Map.entry("error.gl.bank.splitTotalMismatch", java.util.List.of(ARG_YEN, ARG_YEN)),
            Map.entry("error.gl.bank.openingBalanceMismatch", java.util.List.of(ARG_DATE_RANGE, ARG_YEN, ARG_YEN)),
            Map.entry("error.gl.bank.closingBalanceMismatch", java.util.List.of(ARG_DATE_RANGE, ARG_YEN, ARG_YEN)),
            // 自動仕訳の規則で選べない科目（#1828）。DBに実在する科目コードだけ。
            Map.entry("error.gl.postingRule.accountDisabled", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.gl.bank.glAccountNotFound", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.gl.bank.taxCodeNotFound", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.gl.bank.taxDirectionMismatch", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.gl.bank.parseFailed", java.util.List.of(ARG_BANK_PARSE_LIST)),
            // 会計の資料を廃棄できる日（yyyy-MM-dd）だけ（#1579）
            Map.entry("error.document.accountingRetention", java.util.List.of(ARG_DATE_RANGE)),
            Map.entry("error.lifecycle.duplicateActiveCaseSameDate", java.util.List.of(ARG_DOCUMENT_NO_LIST)),
            Map.entry("error.lifecycle.resignationRequiredTasks", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.contract.quotationDraftNotReusable",
                    java.util.List.of(ARG_DOCUMENT_NO_LIST, Pattern.compile("準備中|稼動中|終了|解約"))),
            Map.entry("error.contract.quotationDraftPriceHistory", java.util.List.of(ARG_DOCUMENT_NO_LIST)),
            Map.entry("error.invoice.transferPaymentMonthClosed",
                    java.util.List.of(ARG_DOCUMENT_NO_LIST, ARG_DATE_RANGE, YEAR_MONTH_LIST)),
            Map.entry("error.workRecord.invoicedEdit2", java.util.List.of(ARG_DOCUMENT_NO_LIST)),
            Map.entry("error.workRecord.invoicedDelete2", java.util.List.of(ARG_DOCUMENT_NO_LIST)),
            Map.entry("error.contract.document.reconcileExternalCheckFailed", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.changeRequest.unknownField", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("contract.compliance.missingFields", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.privacy.holdPartialStart", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.survey.duplicateQuestionKey", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.survey.unknownQuestion", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.workCalendar.holidayInvalidLines", java.util.List.of(ARG_LINE_LIST)),
            Map.entry("error.workCalendar.holidayDuplicateLines", java.util.List.of(ARG_LINE_LIST)),
            Map.entry("error.staffing.scenarioOverAllocation", java.util.List.of(ARG_DATE_RANGE, ARG_DECIMAL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed", java.util.List.of(ARG_LABEL, ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.engineerSelf", java.util.List.of(ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.organizationManager", java.util.List.of(ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.primarySales", java.util.List.of(ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.specificUser", java.util.List.of(ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.role", java.util.List.of(ARG_LABEL, ARG_LABEL)),
            Map.entry("error.lifecycle.assigneeResolutionFailed.applicant", java.util.List.of(ARG_LABEL)),
            Map.entry("error.payroll.contractError", java.util.List.of(ARG_LABEL)),
            Map.entry("error.survey.answerRequiredForQuestion", java.util.List.of(ARG_LABEL)),
            Map.entry("error.survey.invalidAnswerForQuestion", java.util.List.of(ARG_LABEL)),
            Map.entry("error.mail.unresolvedVariables", java.util.List.of(ARG_VARIABLE_LIST)),
            Map.entry("error.emailTemplate.unknownVariable", java.util.List.of(ARG_VARIABLE_LIST)),
            // 入力検証（#1437）。fieldInvalidはサーバ固定の項目code、fieldTooLongは
            // 画面ラベルのmessage key（KNOWN_FIELD_LABEL_KEYSで項目名へ解決）と上限文字数だけ。
            Map.entry("error.validation.fieldInvalid", java.util.List.of(ARG_CODE_LIST)),
            Map.entry("error.validation.fieldTooLong", java.util.List.of(ARG_CODE_LIST)),
            // 会計帳簿（#1566）。引数は YYYY-MM-DD の日付と税区分コードのみ。
            Map.entry("error.gl.period.notFoundForDate", java.util.List.of(ARG_DATE_RANGE)),
            Map.entry("error.gl.setting.duplicateEffectiveFrom", java.util.List.of(ARG_DATE_RANGE)),
            Map.entry("error.gl.taxCode.notEffectiveOnDate", java.util.List.of(ARG_CODE_LIST, ARG_DATE_RANGE)));

    /**
     * 差し込み値が行番号・対象者IDなどの数値だけであるkey（PR #1424 review 高5）。
     * {@code SafeErrorPolicyArgumentLedgerTest} の {@code NUMERIC_ONLY} に対応する台帳で、
     * 理由は各keyの値に書く。数値以外（文字列・真偽値・enum）は通さず数値の0に倒す
     * （数字だけの文字列は保存形式からの読み直しとして数値へ戻す）。
     * 文言側は {@code {0,number,#}} 形式で桁区切りを付けない（対象者IDが「12,345」に
     * 化けないようにするため。review 低1）。
     */
    private static final java.util.Map<String, String> NUMERIC_ONLY_ARG_KEYS = java.util.Map.ofEntries(
            // 健康・ストレスチェックCSV取込（HealthServiceImpl）。引数は行番号・対象者IDの数値だけ。
            java.util.Map.entry("error.health.csvRowInvalid", "行番号のみ"),
            java.util.Map.entry("error.health.csvDuplicateWorkerDetail", "行番号と対象者IDのみ"),
            java.util.Map.entry("error.health.csvWorkerNotFound", "行番号と対象者IDのみ"),
            java.util.Map.entry("error.health.csvWorkerIneligible", "行番号と対象者IDのみ"),
            java.util.Map.entry("error.health.csvCompleted", "行番号と対象者IDのみ"),
            java.util.Map.entry("error.health.csvWorkerNotInRoundDetail", "行番号と対象者IDのみ"),
            java.util.Map.entry("error.health.stressCsvTakenDateRequired", "行番号のみ"),
            java.util.Map.entry("error.health.stressCsvTakenDateNotAllowed", "行番号のみ"),
            java.util.Map.entry("error.health.stressCsvTakenDateFuture", "行番号のみ"),
            java.util.Map.entry("error.health.stressCsvTakenDateOutsidePeriod", "行番号のみ"),
            java.util.Map.entry("error.bpAvailabilityIngestion.duplicate", "既存ジョブIDのみ"),
            // 会計帳簿（#1567〜#1569）。金額・件数上限の数値のみ。
            java.util.Map.entry("error.gl.entry.unbalanced", "借方・貸方の整数円金額のみ"),
            java.util.Map.entry("error.gl.closing.notReady.pendingAutoJournal", "止まった一覧の件数のみ"),
            java.util.Map.entry("error.gl.closing.notReady.postingInProgress", "作成途中の依頼の件数のみ"),
            java.util.Map.entry("error.gl.closing.notReady.draftsRemain", "下書き件数のみ"),
            java.util.Map.entry("error.gl.book.pdfRowLimitExceeded", "PDF出力の上限件数のみ"));

    /** 数値だけのkeyの引数を数値へ寄せる。数字だけの文字列は読み直し、他は0（元の値は出さない）。 */
    private static Number parseNumericArg(Object arg) {
        if (arg instanceof String value && value.matches("-?[0-9]{1,18}")) {
            try {
                return Long.valueOf(value);
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static boolean matchesShape(String messageKey, int index, Object arg) {
        java.util.List<Pattern> shapes = messageKey == null ? null : SHAPED_ARGS_BY_KEY.get(messageKey);
        return shapes != null && index < shapes.size() && arg instanceof String value
                && shapes.get(index).matcher(value).matches();
    }

    private static Set<String> loadAllowedMessageKeys() {
        Set<String> keys = new HashSet<>(Set.of(
            "error.accessDenied", "error.invoice.acceptFailed", "error.invoice.cancelFailed",
            "error.invoice.dispatchFailed", "error.invoice.downloadFailed", "error.invoice.inboundListFailed",
            "error.invoice.notFound", "error.invoice.customerNotFound", "error.invoice.statusHistoryFailed",
            "error.invoice.webhookFailed", "error.invoice.previewFailed", "error.invoice.rejectFailed",
            "error.invoice.localStateUpdateFailed", "error.integration.maxAttemptsExceeded",
            "error.common.optimisticLock", "error.date.invalidYearMonth", "error.system.unexpected"));
        // アプリケーションに同梱した既定カタログだけを許可し、外部MessageSourceの任意キーは受け付けない。
        try (InputStream stream = SafeErrorPolicy.class.getClassLoader().getResourceAsStream("messages.properties")) {
            if (stream != null) {
                Properties properties = new Properties();
                properties.load(stream);
                properties.stringPropertyNames().stream()
                        .filter(key -> MESSAGE_KEY.matcher(key).matches())
                        .forEach(keys::add);
            }
        } catch (IOException | RuntimeException ignored) {
            // カタログの読取失敗時は明示的allowlistだけで安全側に倒す。
        }
        return Set.copyOf(keys);
    }

    private static final Set<String> ALLOWED_FIXED_MESSAGES = Set.of(
            "このインボイスはすでに送信されています（または送信キューにあります）。",
            "レビュー待ちのインボイスではありません。",
            "対象が見つかりません。",
            "対象のインボイスが見つかりません。",
            "対象の電子請求書が見つかりません。",
            "入力内容に誤りがあります。",
            "ステータス更新の競合が発生しました。",
            "打消し電文はすでに送信キューにあります。",
            "XMLの生成に失敗しました。",
            "CreditNote XMLの生成に失敗しました。",
            "XMLのアーカイブに失敗しました。",
            "デジタルインボイスプロバイダが未設定です。本番送信は拒否されます。",
            "デジタルインボイス Webhook HMAC 秘密鍵が未設定です。送信を拒否します。",
            "現在のパスワードが正しくありません",
            "パスワードは8文字以上で英字と数字を含めてください",
            "新しいパスワードは現在のパスワードと同じにできません",
            "氏名は必須です",
            "対象月はYYYY-MM形式で指定してください",
            "実績時間は0以上を指定してください",
            "連携成功", "同期成功", "売上登録完了", "仕入登録完了", "外部連携成功",
            "ジョブ登録完了", "ワーカーによるジョブ実行開始", "手動リトライにより再実行待ちへ変更",
            "最大試行回数を超過しました。", "連携処理の結果を記録しました。",
            "デジタルインボイスを送信しました。", "打消し電文を送信しました。",
            "受信XMLの処理を完了しました。", "ジョブをキャンセルしました。",
            "REASON_CLIENT_CANCEL", "REASON_AMOUNT_CORRECTION", "REASON_DUPLICATE",
            "REASON_DISPUTE", "REASON_OTHER");

    // Map.of は10組が上限のため ofEntries で列挙する（410・415 を加えて12組）。
    private static final Map<Integer, String> STATUS_MESSAGES = Map.ofEntries(
            Map.entry(400, DEFAULT_BUSINESS_MESSAGE),
            Map.entry(401, "認証が必要です。"),
            Map.entry(403, "アクセス権限がありません。"),
            Map.entry(404, "対象が見つかりません。"),
            Map.entry(409, "他の操作と競合しました。再読み込みして再試行してください。"),
            Map.entry(410, "対象は既に削除されています。"),
            Map.entry(413, "送信データのサイズが上限を超えています。"),
            // 415は入力側の誤り（業務エラー）であり、keyを解決できない場合の文言は400と同じ固定文言にする。
            // NF-06の取込filterは415のfallbackを従来から400の固定文言にしており、その応答を変えない。
            Map.entry(415, DEFAULT_BUSINESS_MESSAGE),
            Map.entry(429, "短時間にリクエストが集中しています。時間をおいて再試行してください。"),
            Map.entry(502, "外部サービスとの連携に失敗しました。"),
            Map.entry(503, "外部サービスを利用できません。"),
            Map.entry(500, DEFAULT_SYSTEM_MESSAGE));

    private SafeErrorPolicy() {
    }

    /** 許可済みstatusの固定文言（keyを使わない応答用）。許可外のstatusは500の文言。 */
    public static String statusMessage(int code) {
        return STATUS_MESSAGES.getOrDefault(safeHttpCode(code), DEFAULT_SYSTEM_MESSAGE);
    }

    /**
     * 許可済みstatusの文言を利用者のlocaleで返す（bundleの {@code error.http.<status>}）。MessageSourceが無い・keyを
     * 解決できない場合は {@link #statusMessage(int)} の日本語の固定文言にする（RB-I18N P3-N2-2、RB-NF02 review R-1）。
     */
    public static String statusMessage(int code,
                                       org.springframework.context.MessageSource source,
                                       java.util.Locale locale) {
        int safeCode = safeHttpCode(code);
        return localizedMessage("error.http." + safeCode, statusMessage(safeCode), source, locale);
    }

    /**
     * 固定文言のkeyを利用者のlocaleで解決する。keyが同梱カタログに無い・解決できない場合は {@code fallback}
     * （日本語の固定文言）を返し、raw keyや例外の内容は返さない。
     */
    public static String localizedMessage(String key, String fallback,
                                          org.springframework.context.MessageSource source,
                                          java.util.Locale locale) {
        if (!isConfiguredMessageKey(key, source, locale)) {
            return fallback;
        }
        try {
            String resolved = source.getMessage(key, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            return resolved == null || resolved.isBlank() ? fallback : LogRedaction.redact(resolved);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    public static boolean isAllowedMessageKey(String key) {
        return key != null && MESSAGE_KEY.matcher(key).matches() && ALLOWED_MESSAGE_KEYS.contains(key);
    }

    public static boolean isAllowedFixedMessage(String message) {
        return message != null && ALLOWED_FIXED_MESSAGES.contains(message);
    }

    public static String safeErrorCode(String code) {
        if (code == null || !ERROR_CODE.matcher(code).matches()) {
            return "UNCLASSIFIED_ERROR";
        }
        return code;
    }

    public static String errorCategory(String code) {
        String safeCode = safeErrorCode(code);
        return isSystemCode(safeCode) || "MAX_ATTEMPTS_EXCEEDED".equals(safeCode)
                || "STALE_LEASE".equals(safeCode) || "TIMEOUT".equals(safeCode) ? "SYSTEM" : "BUSINESS";
    }

    /**
     * 業務例外のcodeを外部へ返せるHTTP statusへ丸める。許可外のcodeは500（SYSTEM）とする。
     * 410は廃棄済み文書のファイルのように、もう存在しないものへの要求を障害と区別するため許可する（#1003）。
     * 413は上限超過を利用者・監視の双方で障害と区別するため許可する（NF-06 B-NF06-4。chunked転送で
     * filterのContent-Length検査を通過した取込bodyの超過もHTTP 413で返す）。
     * 415は添付できないファイル形式の拒否を500（SYSTEM）にしないため許可する（NF-02 P3-N2-1。
     * サービスデスク添付の {@code error.file.typeNotAllowed}）。
     */
    public static int safeHttpCode(int code) {
        return switch (code) {
            case 400, 401, 403, 404, 409, 410, 413, 415, 429, 500, 502, 503 -> code;
            default -> 500;
        };
    }

    public static String safeJobMessage(String code, String candidate) {
        if (isAllowedMessageKey(candidate) || isAllowedFixedMessage(candidate)) {
            return candidate;
        }
        if (candidate != null && candidate.matches("REASON_[A-Z0-9_]{1,48}")
                && isAllowedFixedMessage(candidate)) {
            return candidate;
        }
        return switch (safeErrorCode(code)) {
            case "SEND_ERROR", "VALIDATION_FAILED", "DISPATCH_FAILED" -> "error.invoice.dispatchFailed";
            case "ACCEPT_FAILED" -> "error.invoice.acceptFailed";
            case "CANCEL_FAILED" -> "error.invoice.cancelFailed";
            case "DOWNLOAD_FAILED" -> "error.invoice.downloadFailed";
            case "INBOUND_LIST_FAILED" -> "error.invoice.inboundListFailed";
            case "STATUS_HISTORY_FAILED" -> "error.invoice.statusHistoryFailed";
            case "MAX_ATTEMPTS_EXCEEDED" -> "error.integration.maxAttemptsExceeded";
            default -> isSystemCode(code) ? SYSTEM_ERROR_KEY : "連携処理の結果を記録しました。";
        };
    }

    public static String safeBusinessJobMessage(BusinessException exception) {
        if (exception == null) {
            return safeJobMessage("VALIDATION_FAILED", null);
        }
        String candidate = exception.getMessageKey() != null ? exception.getMessageKey() : exception.getMessage();
        return safeJobMessage(String.valueOf(exception.getCode()), candidate);
    }

    public static String resolveBusinessMessage(BusinessException exception,
                                                  org.springframework.context.MessageSource source,
                                                  java.util.Locale locale) {
        int code = safeHttpCode(exception == null ? 500 : exception.getCode());
        if (exception != null && isConfiguredMessageKey(exception.getMessageKey(), source, locale)) {
            try {
                Object[] safeArgs = interviewStatusArgs(exception.getMessageKey(), exception.getArgs(),
                        source, locale);
                if (safeArgs == null) {
                    safeArgs = bpComplianceArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = contractTemplateFieldArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = missingFieldCodeArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = documentMissingItemArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = laborConditionFieldArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = fieldTooLongArgs(exception.getMessageKey(), exception.getArgs(),
                            source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = bankParseErrorArgs(exception, source, locale);
                }
                if (safeArgs == null) {
                    safeArgs = safeArgs(exception.getMessageKey(), exception.getArgs());
                }
                String resolved = source.getMessage(exception.getMessageKey(), safeArgs,
                        null, locale == null ? java.util.Locale.getDefault() : locale);
                if (resolved != null && !resolved.isBlank()) {
                    return LogRedaction.redact(resolved);
                }
            } catch (RuntimeException ignored) {
                // エラー処理中の例外で生メッセージへフォールバックしない。
            }
        }
        if (exception != null && isAllowedFixedMessage(exception.getMessage())) {
            return exception.getMessage();
        }
        // keyを解決できない業務例外（日本語の生文言を含む）はstatus別の文言にする。利用者のlocaleで返す。
        return statusMessage(code, source, locale);
    }

    /**
     * 非同期ジョブの {@code error_message} へ保存する文言（#661）。例外の
     * {@code getMessage()} はmessage keyそのもの（例: {@code error.ai.modelUnavailable}）であり、
     * そのまま保存すると画面にkeyが出て原因もmodel名も分からない。同梱カタログのkeyだけを
     * 安全な差し込み値で解決し、解決できないものはstatus別の固定文言にする。
     * 要求のlocaleを持たない非同期処理のため、他の固定の失敗文言と同じ日本語で保存する。
     */
    public static String persistedBusinessMessage(BusinessException exception,
                                                  org.springframework.context.MessageSource source) {
        return resolveBusinessMessage(exception, source, java.util.Locale.JAPANESE);
    }

    /** 保存形式の区切り（key と安全な差し込み値の間。表示文には現れない制御文字）。 */
    private static final String PERSISTED_ARG_SEPARATOR = "\u001f";

    /**
     * 取込ジョブの {@code error_message} へ保存する値（#1235）。
     * 以前は日本語の解決済み文言を保存していたため、後から表示言語を変えても
     * 失敗理由だけ日本語のまま残った。message key と安全な差し込み値だけを保存し、
     * 表示時に {@link #resolvePersistedMessage} が利用者の言語で解決する。
     * key を解決できない例外は status 別の key に倒す（生文言は保存しない）。
     */
    public static String persistedBusinessMessageKey(BusinessException exception) {
        if (exception == null || !isAllowedMessageKey(exception.getMessageKey())) {
            return "error.http." + safeHttpCode(exception == null ? 500 : exception.getCode());
        }
        String key = exception.getMessageKey();
        Object[] safe = safeArgs(key, exception.getArgs());
        if (safe == null || safe.length == 0) {
            return key;
        }
        StringBuilder stored = new StringBuilder(key);
        for (Object arg : safe) {
            stored.append(PERSISTED_ARG_SEPARATOR).append(String.valueOf(arg));
        }
        return stored.toString();
    }

    /**
     * 旧形式（日本語の解決済み文言で保存された失敗理由）から key への対応（#1235）。
     * 取込3経路で実際に保存され得た固定文言だけを持つ。未知の文言は原文のまま返す
     * （値を消さない。ただし新規保存は key 形式なので増えない）。
     */
    private static final Map<String, String> LEGACY_PERSISTED_MESSAGE_KEYS = Map.ofEntries(
            Map.entry("外部サービスを利用できません。", "error.http.503"),
            Map.entry("外部サービスとの連携に失敗しました。", "error.http.502"),
            Map.entry("システムエラーが発生しました。", "error.http.500"),
            Map.entry("入力内容を確認してください。", "error.http.400"),
            Map.entry("認証が必要です。", "error.http.401"),
            Map.entry("アクセス権限がありません。", "error.http.403"),
            Map.entry("対象が見つかりません。", "error.http.404"),
            Map.entry("他の操作と競合しました。再読み込みして再試行してください。", "error.http.409"),
            Map.entry("AIによる解析に失敗しました。", "error.projectIngestion.aiFailed"),
            Map.entry("AI解析に失敗しました。再解析をお試しください", "error.resume.aiFailed"),
            Map.entry("テキストの抽出に失敗しました。", "error.projectIngestion.extractFailed"),
            Map.entry("テキストの抽出に失敗しました", "error.resume.extractFailed"),
            Map.entry("テキスト抽出に失敗しました。", "error.ingestion.textExtractionFailed"),
            Map.entry("テキスト抽出に失敗しました。画像 PDF または空ファイルの可能性があります。",
                    "error.ingestion.textExtractionFailedFile"),
            Map.entry("内部エラーが発生しました。", "error.ingestion.internalError"),
            Map.entry("解析に失敗しました。原本を見ながら手入力してください。",
                    "error.ingestion.parseFailedManual"),
            Map.entry("ファイルが大きすぎるか、内容が複雑すぎるため解析できませんでした。",
                    "error.ingestion.fileTooComplex"),
            Map.entry("AIサービスに接続できません", "error.ai.unavailable"),
            Map.entry("AI利用上限に達しました", "error.ai.quota"),
            Map.entry("AI機能は現在無効化されています", "error.ai.disabled"),
            Map.entry("AIのAPIキーが設定されていません", "error.ai.apiKeyNotSet"),
            Map.entry("AI APIクライアントエラーが発生しました", "error.ai.clientError"),
            Map.entry("AI APIサーバーが一時的に利用できません", "error.ai.serverError"),
            Map.entry("AI APIへの接続に失敗しました", "error.ai.networkError"),
            Map.entry("AI呼び出し中に予期しないエラーが発生しました", "error.ai.unexpected"),
            Map.entry("AI応答の解析に失敗しました", "error.ai.parseError"),
            Map.entry("AIエンドポイントURLが許可されていません", "error.ai.endpointNotAllowed"),
            Map.entry("AI APIの認証に失敗しました。管理者はAPIキーと利用権限をご確認ください。",
                    "error.ai.authError"));

    /** 旧形式のモデル不可文言（model名入り）から model名だけを取り出す。 */
    private static final Pattern LEGACY_MODEL_UNAVAILABLE = Pattern.compile(
            "AIモデル（(.{1,128})）が利用できません。モデル名の誤り、または提供終了の可能性があります。"
                    + "管理者は ai\\.model の設定をご確認ください。");

    /**
     * 保存済みの失敗理由を利用者の言語で表示する文言にする（#1235）。
     * key 形式（新規）と日本語文言形式（旧）の両方を受ける。差し込み値は
     * 保存時と同じ安全判定を通し直し、通らない値は「入力値」に倒す。
     */
    public static String resolvePersistedMessage(String stored,
                                                 org.springframework.context.MessageSource source,
                                                 java.util.Locale locale) {
        if (stored == null || stored.isBlank() || source == null) {
            return stored;
        }
        String key = null;
        Object[] args = null;
        String[] parts = stored.split(PERSISTED_ARG_SEPARATOR, -1);
        if (isAllowedMessageKey(parts[0])) {
            key = parts[0];
            if (parts.length > 1) {
                Object[] raw = new Object[parts.length - 1];
                System.arraycopy(parts, 1, raw, 0, raw.length);
                args = interviewStatusArgs(key, raw, source, locale);
                if (args == null) {
                    args = fieldTooLongArgs(key, raw, source, locale);
                }
                if (args == null) {
                    args = safeArgs(key, raw);
                }
            }
        } else if (LEGACY_PERSISTED_MESSAGE_KEYS.containsKey(stored)) {
            key = LEGACY_PERSISTED_MESSAGE_KEYS.get(stored);
        } else {
            java.util.regex.Matcher matcher = LEGACY_MODEL_UNAVAILABLE.matcher(stored);
            if (matcher.matches() && AI_MODEL_ID.matcher(matcher.group(1)).matches()) {
                key = AI_MODEL_UNAVAILABLE_KEY;
                args = new Object[]{matcher.group(1)};
            }
        }
        if (key == null) {
            return stored;
        }
        try {
            String resolved = source.getMessage(key, args, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            return resolved == null || resolved.isBlank() ? stored : LogRedaction.redact(resolved);
        } catch (RuntimeException ignored) {
            return stored;
        }
    }

    /** メッセージ本文を直接許可せず、設定済みリソースのキーだけを応答へ使う。 */
    private static boolean isConfiguredMessageKey(String key,
                                                   org.springframework.context.MessageSource source,
                                                   java.util.Locale locale) {
        if (!isAllowedMessageKey(key) || source == null) {
            return false;
        }
        try {
            String resolved = source.getMessage(key, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            return resolved != null && !resolved.isBlank();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static String resolveMessageKey(String key,
                                           org.springframework.context.MessageSource source,
                                           java.util.Locale locale) {
        String forbidden = statusMessage(403, source, locale);
        if (!isAllowedMessageKey(key) || source == null) {
            return forbidden;
        }
        try {
            String resolved = source.getMessage(key, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            return resolved == null || resolved.isBlank() ? forbidden : LogRedaction.redact(resolved);
        } catch (RuntimeException ignored) {
            return forbidden;
        }
    }

    /**
     * 面談の状態遷移拒否（#1317）とメール種類・状態の食い違い（#1388）。
     * 差し込み値はサーバ固定の状態 code だけなので、画面と同じ業務の言葉
     * （interview.status.*）へ利用者の言語で解決する。RESCHEDULE は状態でなく
     * 操作名なので interview.reschedule を、メール種類（INVITE/CHANGE/CANCEL）は
     * 画面の履歴表示と同じ emailTemplate.type.* を使う。
     * 未知の code は生の文字列を出さず「入力値」に倒す。対象 key でない場合は null。
     */
    private static Object[] interviewStatusArgs(String messageKey, Object[] args,
                                                org.springframework.context.MessageSource source,
                                                java.util.Locale locale) {
        if (!"error.interview.invalidTransition".equals(messageKey)
                && !"error.interview.mailKindStatusMismatch".equals(messageKey)) {
            return null;
        }
        if (args == null || args.length == 0) {
            return new Object[]{"入力値", "入力値"};
        }
        java.util.Locale target = locale == null ? java.util.Locale.getDefault() : locale;
        Object[] labels = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            String code = args[i] instanceof String value ? value : null;
            String key = switch (code == null ? "" : code) {
                case "ADJUSTING", "CONFIRMED", "DONE", "CANCELLED", "NO_SHOW" ->
                        "interview.status." + code;
                case "RESCHEDULE" -> "interview.reschedule";
                case "INVITE" -> "emailTemplate.type.interviewInvite";
                case "CHANGE" -> "emailTemplate.type.interviewChange";
                case "CANCEL" -> "emailTemplate.type.interviewCancel";
                default -> null;
            };
            String label = key == null ? null : source.getMessage(key, null, null, target);
            labels[i] = label == null || label.isBlank() ? "入力値" : label;
        }
        return labels;
    }

    /**
     * BP発注コンプライアンス拒否の差し込み値を、既知 finding code の項目名列へ解決する。
     * 対象 key でない場合は null（通常の safeArgs へ）。既知 code が1つも無い場合は
     * 「入力値」に倒し、未知の文字列をそのまま出さない。
     */
    private static Object[] bpComplianceArgs(BusinessException exception,
                                             org.springframework.context.MessageSource source,
                                             java.util.Locale locale) {
        if (!BP_COMPLIANCE_ARG_KEYS.contains(exception.getMessageKey())) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String codes)) {
            return new Object[]{"入力値"};
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String code : codes.split(",")) {
            String trimmed = code.trim();
            // 日数超過は CODE@起算日>支払日>上限日数 の形で詳細が付く（#1141）。
            // 日付・日数の形をした値だけを通し、それ以外は項目名だけに倒す。
            String detail = null;
            int at = trimmed.indexOf('@');
            if (at > 0) {
                detail = trimmed.substring(at + 1);
                trimmed = trimmed.substring(0, at);
            }
            if (!KNOWN_BP_COMPLIANCE_FINDING_CODES.contains(trimmed)) {
                continue;
            }
            String label = null;
            if (detail != null && "EXCEEDS_MAX_PAYMENT_DAYS".equals(trimmed)
                    && detail.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}>[0-9]{4}-[0-9]{2}-[0-9]{2}>[0-9]{1,4}")) {
                String[] parts = detail.split(">");
                label = source.getMessage(
                        "error.contract.bpCompliance.finding.EXCEEDS_MAX_PAYMENT_DAYS.detail",
                        new Object[]{parts[0], parts[1], parts[2]}, null,
                        locale == null ? java.util.Locale.getDefault() : locale);
            }
            if (label == null || label.isBlank()) {
                label = source.getMessage(
                        "error.contract.bpCompliance.finding." + trimmed, null, null,
                        locale == null ? java.util.Locale.getDefault() : locale);
            }
            if (label != null && !label.isBlank()) {
                labels.add(label);
            }
        }
        return new Object[]{labels.isEmpty() ? "入力値" : String.join("; ", labels)};
    }

    /**
     * 契約書テンプレート項目エラーの差し込み値を、既知の項目keyの項目名列へ解決する。
     * 対象 key でない場合は null（通常の safeArgs へ）。未知項目エラーでは未知key自体が
     * 対象のため、カタログに無いkeyはそのまま出さず「入力値」に倒す。
     */
    private static Object[] contractTemplateFieldArgs(BusinessException exception,
                                                      org.springframework.context.MessageSource source,
                                                      java.util.Locale locale) {
        if (!CONTRACT_TEMPLATE_FIELD_ARG_KEYS.contains(exception.getMessageKey())) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String keys)) {
            return new Object[]{"入力値"};
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String key : keys.split(",")) {
            String trimmed = key.trim();
            if (!com.ses.common.contract.ContractTemplateFields.isKnownKey(trimmed)) {
                // 未知項目エラーでは typo の特定が目的のため、識別子の形をしたkey名だけ通す。
                if ("error.contractTemplate.unknownField".equals(exception.getMessageKey())
                        && trimmed.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {
                    labels.add(trimmed);
                }
                continue;
            }
            String label = source.getMessage(
                    "contractTemplate.field." + trimmed, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            if (label != null && !label.isBlank()) {
                labels.add(label);
            }
        }
        return new Object[]{labels.isEmpty() ? "入力値" : String.join("; ", labels)};
    }

    /**
     * 労働条件の不足・食い違いの項目 code 列を、利用者の言語の項目名（laborCondition.*）へ解決する。
     * 対象 key でない場合は null。既知 code だけの列でなければ「入力値」に倒す。
     */
    private static Object[] laborConditionFieldArgs(BusinessException exception,
                                                    org.springframework.context.MessageSource source,
                                                    java.util.Locale locale) {
        if (exception.getMessageKey() == null
                || !LABOR_CONDITION_FIELD_ARG_KEYS.contains(exception.getMessageKey())) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String codes)) {
            return new Object[]{"入力値"};
        }
        java.util.Locale target = locale == null ? java.util.Locale.getDefault() : locale;
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String code : codes.split(",")) {
            String trimmed = code.trim();
            if (!KNOWN_LABOR_CONDITION_FIELD_CODES.contains(trimmed)) {
                return new Object[]{"入力値"};
            }
            labels.add(source.getMessage("laborCondition." + trimmed, null, trimmed, target));
        }
        return new Object[]{String.join(target.getLanguage().equals("en") || target.getLanguage().equals("ko")
                ? ", " : "、", labels)};
    }

    /**
     * 雇用条件・待遇明示書・抵触日通知の未登録の差し込み値を、既知の不足項目 code の項目名列へ解決する。
     * 対象 key でない場合は null（通常の safeArgs へ）。既知 code が1つも無い場合は
     * 「入力値」に倒し、未知の文字列をそのまま出さない。
     */
    private static Object[] missingFieldCodeArgs(BusinessException exception,
                                                 org.springframework.context.MessageSource source,
                                                 java.util.Locale locale) {
        Set<String> knownCodes = exception.getMessageKey() == null ? null
                : MISSING_FIELD_CODES_BY_KEY.get(exception.getMessageKey());
        if (knownCodes == null) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String codes)) {
            return new Object[]{"入力値"};
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String code : codes.split(",")) {
            String trimmed = code.trim();
            if (!knownCodes.contains(trimmed)) {
                continue;
            }
            String label = source.getMessage(
                    exception.getMessageKey() + ".field." + trimmed, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            if (label != null && !label.isBlank()) {
                labels.add(label);
            }
        }
        return new Object[]{labels.isEmpty() ? "入力値" : String.join("、", labels)};
    }

    /**
     * 法定帳票の必須項目不足（#1024）。差し込み値は不足項目の文言key列
     * （サーバ固定の語彙。cpp.* / doc.* の項目名keyだけ）で、利用者入力は含まない。
     * 表示時に項目名へ利用者の言語で解決する。カタログに無いkeyは落とす。
     */
    private static Object[] documentMissingItemArgs(BusinessException exception,
                                                    org.springframework.context.MessageSource source,
                                                    java.util.Locale locale) {
        if (!"contract.compliance.missingDocumentItems".equals(exception.getMessageKey())) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String keys)) {
            return new Object[]{"入力値"};
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String key : keys.split(",")) {
            String trimmed = key.trim();
            if (!trimmed.matches("(cpp|doc)\\.[A-Za-z0-9.]+")
                    || !isAllowedMessageKey(trimmed)) {
                continue;
            }
            String label = source.getMessage(trimmed, null, null,
                    locale == null ? java.util.Locale.getDefault() : locale);
            if (label != null && !label.isBlank()) {
                labels.add(label);
            }
        }
        return new Object[]{labels.isEmpty() ? "入力値" : String.join("、", labels)};
    }

    /**
     * 長さ超過の差し込み値を、既知の画面ラベルkeyの項目名と上限文字数へ解決する。
     * 対象keyでない場合は null（通常の safeArgs へ）。未知のkey・内部のfield名は
     * そのまま出さず「入力値」に倒す。上限は保存形式から読み直した数字文字列も
     * 数値へ戻す（文言の {1,number,#} が文字列で整形失敗しないため）。
     */
    private static Object[] fieldTooLongArgs(String messageKey, Object[] args,
                                             org.springframework.context.MessageSource source,
                                             java.util.Locale locale) {
        if (!"error.validation.fieldTooLong".equals(messageKey)) {
            return null;
        }
        Object labelKey = args == null || args.length == 0 ? null : args[0];
        String label = labelKey instanceof String key && KNOWN_FIELD_LABEL_KEYS.contains(key)
                ? source.getMessage(key, null, null,
                        locale == null ? java.util.Locale.getDefault() : locale)
                : null;
        Object max = args == null || args.length < 2 ? 0 : args[1];
        if (!(max instanceof Number)) {
            max = parseNumericArg(max);
        }
        return new Object[]{label == null || label.isBlank() ? "入力値" : label, max};
    }

    /**
     * 銀行明細CSVの読取失敗（#1573）。「行番号:理由コード」の列だけを検証し、
     * 4言語の {@code error.gl.bank.parseReason.<CODE>} へ解決して返す。自由文や生CSV値は通さない。
     */
    private static Object[] bankParseErrorArgs(BusinessException exception,
                                               org.springframework.context.MessageSource source,
                                               java.util.Locale locale) {
        if (!"error.gl.bank.parseFailed".equals(exception.getMessageKey())) {
            return null;
        }
        Object[] args = exception.getArgs();
        if (args == null || args.length == 0 || !(args[0] instanceof String encoded)
                || !ARG_BANK_PARSE_LIST.matcher(encoded).matches()) {
            return new Object[]{"入力値"};
        }
        java.util.Locale target = locale == null ? java.util.Locale.getDefault() : locale;
        java.util.List<String> formatted = new java.util.ArrayList<>();
        for (String token : encoded.split(",")) {
            java.util.regex.Matcher m = ARG_BANK_PARSE_ITEM.matcher(token);
            if (!m.matches()) {
                return new Object[]{"入力値"};
            }
            int row = Integer.parseInt(m.group(1));
            String reasonCode = m.group(2);
            if (!KNOWN_BANK_PARSE_REASON_CODES.contains(reasonCode)) {
                return new Object[]{"入力値"};
            }
            String reason = source.getMessage("error.gl.bank.parseReason." + reasonCode,
                    null, reasonCode, target);
            String item = source.getMessage("error.gl.bank.parseRowDetail",
                    new Object[]{row, reason}, row + ": " + reason, target);
            formatted.add(item);
        }
        return new Object[]{formatted.isEmpty() ? "入力値" : String.join(" / ", formatted)};
    }

    private static Object[] safeArgs(String messageKey, Object[] args) {
        if (args == null || args.length == 0) {
            return null;
        }
        boolean statusArgs = messageKey != null && STATUS_ARG_MESSAGE_KEYS.contains(messageKey);
        boolean configArgs = messageKey != null && messageKey.startsWith(CONFIG_ARG_MESSAGE_KEY_PREFIX);
        boolean extensionArgs = messageKey != null && EXTENSION_ARG_MESSAGE_KEYS.contains(messageKey);
        Object[] result = new Object[Math.min(args.length, 8)];
        for (int i = 0; i < result.length; i++) {
            Object arg = args[i];
            if (messageKey != null && NUMERIC_ONLY_ARG_KEYS.containsKey(messageKey)
                    && !(arg instanceof Number)) {
                // 数値だけのkey（台帳 NUMERIC_ONLY）。数字だけの文字列は数値へ戻す
                // （保存形式から読み直した引数は文字列のため）。それ以外は通さず、
                // 文言の {n,number,#} が文字列で整形失敗しないよう数値の0に倒す。
                result[i] = parseNumericArg(arg);
            } else if (arg instanceof Number || arg instanceof Boolean || arg instanceof Enum<?>) {
                result[i] = arg;
            } else if (statusArgs && arg instanceof String value && KNOWN_STATUS_VALUES.contains(value)) {
                result[i] = value;
            } else if (i == 0 && AI_MODEL_UNAVAILABLE_KEY.equals(messageKey)
                    && arg instanceof String value && AI_MODEL_ID.matcher(value).matches()) {
                result[i] = value;
            } else if (i == 0 && UNSUPPORTED_CHARACTERS_KEY.equals(messageKey)
                    && arg instanceof String value && isUnsupportedCharacterList(value)) {
                result[i] = value;
            } else if (configArgs && arg instanceof String value && CONFIG_ARG_VALUE.matcher(value).matches()) {
                result[i] = value;
            } else if (extensionArgs && arg instanceof String value && KNOWN_EXTENSION_LABELS.contains(value)) {
                result[i] = value;
            } else if (messageKey != null && IMPORT_CSV_NUMBER_ARG_KEYS.contains(messageKey)
                    && arg instanceof String value && IMPORT_CSV_NUMBER.matcher(value).matches()) {
                result[i] = value;
            } else if (messageKey != null && IMPORT_CSV_HEADER_ARG_KEYS.contains(messageKey)
                    && arg instanceof String value && IMPORT_CSV_HEADER.matcher(value).matches()
                    && !LONG_DIGIT_RUN.matcher(value).matches()) {
                result[i] = value;
            } else if (arg instanceof String value && YEAR_MONTH_LIST.matcher(value).matches()) {
                result[i] = value;
            } else if (messageKey != null && TERMS_VERSION_ARG_KEYS.contains(messageKey)
                    && arg instanceof String value && TERMS_VERSION.matcher(value).matches()) {
                result[i] = value;
            } else if (messageKey != null && LABOR_CONDITION_FIELD_ARG_KEYS.contains(messageKey)
                    && arg instanceof String value && isLaborConditionFieldCodeList(value)) {
                result[i] = value;
            } else if (messageKey != null && ENGINEER_NAME_ARG_KEYS.contains(messageKey)
                    && arg instanceof String value && ENGINEER_NAME.matcher(value).matches()
                    && !LONG_DIGIT_RUN.matcher(value).matches()) {
                result[i] = value;
            } else if (matchesShape(messageKey, i, arg)) {
                result[i] = arg;
            } else {
                result[i] = "入力値";
            }
        }
        return result;
    }

    private static boolean isUnsupportedCharacterList(String value) {
        if (value.isEmpty() || value.length() > MAX_UNSUPPORTED_CHAR_ARG_LENGTH) {
            return false;
        }
        String[] tokens = value.split(" ", -1);
        if (tokens.length == 0 || tokens.length > MAX_UNSUPPORTED_CHAR_TOKENS) {
            return false;
        }
        for (String token : tokens) {
            if (token.isEmpty() || token.codePointCount(0, token.length()) != 1) {
                return false;
            }
            int cp = token.codePointAt(0);
            int type = Character.getType(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                    || Character.isISOControl(cp)
                    || type == Character.CONTROL || type == Character.FORMAT
                    || type == Character.SURROGATE
                    || cp == '@' || cp == '<' || cp == '>') {
                return false;
            }
        }
        return true;
    }

    private static boolean isLaborConditionFieldCodeList(String value) {
        if (value.isEmpty() || value.length() > 2000) {
            return false;
        }
        for (String code : value.split(", ", -1)) {
            if (!KNOWN_LABOR_CONDITION_FIELD_CODES.contains(code)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSystemCode(String code) {
        return "SEND_ERROR".equals(code) || "DOWNLOAD_FAILED".equals(code)
                || "LOCAL_STATE_UPDATE_FAILED".equals(code) || "PROVIDER_UNAVAILABLE".equals(code)
                || "ARCHIVE_FAILED".equals(code) || "ACCEPT_XML_READ_FAILED".equals(code)
                || "JOB_LIST_ERROR".equals(code) || "JOB_DISPATCH_ERROR".equals(code)
                || "STALE_LIST_ERROR".equals(code) || "STALE_RECOVERY_ERROR".equals(code)
                || "UNKNOWN_JOB_TYPE".equals(code);
    }
}
