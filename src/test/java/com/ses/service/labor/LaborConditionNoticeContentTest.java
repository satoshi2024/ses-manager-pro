package com.ses.service.labor;

import com.ses.common.util.PdfFontUtils;
import com.ses.entity.LaborCondition;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 労働条件通知書の様式項目（#1258）。一般用・派遣用、2024・2026項目。 */
class LaborConditionNoticeContentTest {

    private LaborCondition condition(boolean fixedTerm, boolean shortTime) {
        LaborCondition c = new LaborCondition();
        c.setRevisionReason(LaborCondition.REASON_HIRE);
        c.setContractConclusionDate(LocalDate.of(2026, 10, 1));
        c.setTermType(fixedTerm ? LaborCondition.TERM_FIXED : LaborCondition.TERM_INDEFINITE);
        c.setContractStartDate(LocalDate.of(2026, 11, 1));
        c.setContractEndDate(fixedTerm ? LocalDate.of(2027, 10, 31) : null);
        c.setContinuousStartDate(LocalDate.of(2026, 11, 1));
        c.setRenewalType("POSSIBLE");
        c.setRenewalCriteria("業務量と勤務成績により判断する");
        c.setRenewalLimitType("COUNT");
        c.setRenewalLimitValue(new BigDecimal("4"));
        c.setConversionOpportunityDetail("通算5年を超える契約の期間中に申し込める");
        c.setConversionConditionChangeFlag(0);
        c.setWorkplaceInitial("本社");
        c.setWorkplaceScope("会社の定める事業所");
        c.setJobInitial("システム開発");
        c.setJobScope("会社の定める業務");
        c.setWorkStartTime("09:00");
        c.setWorkEndTime("18:00");
        c.setBreakMinutes(60);
        c.setWorkStyle("FLEX");
        c.setWeeklyScheduledHours(new BigDecimal("40"));
        c.setShortTimeFlag(shortTime ? 1 : 0);
        c.setOvertimeFlag(1);
        c.setHolidaysDetail("土日祝");
        c.setLeaveDetail("年次有給休暇");
        c.setWageType("MONTHLY");
        c.setWageAmount(new BigDecimal("400000"));
        c.setOvertimePremiumRate(new BigDecimal("25"));
        c.setHolidayPremiumRate(new BigDecimal("35"));
        c.setLateNightPremiumRate(new BigDecimal("25"));
        c.setWageClosingDay("月末");
        c.setWagePaymentDay("翌月25日");
        c.setWagePaymentMethod("銀行振込");
        c.setDeductionFlag(1);
        c.setDeductionDetail("社会保険料等");
        c.setSalaryRaiseFlag(1);
        c.setBonusFlag(1);
        c.setRetirementAllowanceFlag(1);
        c.setRetirementAge(65);
        c.setResignationNoticeDays(30);
        c.setDismissalGroundsDetail("就業規則による");
        c.setSocialInsuranceDetail("健康保険・厚生年金");
        c.setEmploymentInsuranceDetail("雇用保険");
        c.setConsultationContactDetail("人事部");
        c.setExplanationRequestContactDetail("人事部長");
        c.setWorkRulesLocation("社内ポータル");
        return c;
    }

    private String text(ComplianceDocumentGenerator.Content content) {
        StringBuilder sb = new StringBuilder();
        content.sections().forEach(section -> {
            sb.append(section.titleKey()).append('\n');
            section.rows().forEach(row -> sb.append(row.labelOverride()).append('=')
                    .append(row.value()).append('\n'));
        });
        return sb.toString();
    }

    @Test
    void 一般用と派遣用に様式の全部の欄が出る() {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new com.ses.config.PdfProperties()));
        for (String form : List.of("GENERAL", "DISPATCH")) {
            LaborCondition c = condition(true, false);
            boolean explanation = LaborNoticeServiceImpl.explanationRightRequired(c, form);
            String text = text(generator.buildLaborConditionNotice(
                    c, List.of(), "確認用要員", "確認用株式会社", "東京都", form, explanation, true));
            for (String label : List.of("契約期間の定め", "契約の更新の有無", "更新上限の有無",
                    "無期転換申込みの機会", "就業の場所（雇入れ直後）", "就業の場所（変更の範囲）",
                    "従事すべき業務の内容（雇入れ直後）", "従事すべき業務の内容（変更の範囲）",
                    "始業・終業の時刻", "休憩時間", "労働時間制", "休日", "休暇", "基本賃金",
                    "割増賃金率", "賃金締切日", "賃金支払日", "昇給", "賞与", "退職手当",
                    "定年制", "解雇の事由", "社会保険の加入", "雇用保険の適用", "相談窓口",
                    "就業規則を確認できる場所", "事業主の名称", "見本")) {
                assertTrue(text.contains(label), form + " に " + label + " が無い:\n" + text);
            }
            // 使わない選択肢も消さず、選んだものへ○を付ける。
            assertTrue(text.contains("○有期") && text.contains("・無期"), text);
            assertTrue(text.contains("○フレックスタイム制"), text);
        }
    }

    @Test
    void 説明を求められる旨は派遣用と一般用の短時間有期に出て無期フルタイム一般用には出ない() {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new com.ses.config.PdfProperties()));

        LaborCondition indefiniteFull = condition(false, false);
        assertFalse(LaborNoticeServiceImpl.explanationRightRequired(indefiniteFull, "GENERAL"));
        String generalText = text(generator.buildLaborConditionNotice(
                indefiniteFull, List.of(), "確認用要員", "確認用株式会社", "東京都",
                "GENERAL", false, false));
        assertFalse(generalText.contains("説明を求めることができる"), generalText);

        assertTrue(LaborNoticeServiceImpl.explanationRightRequired(indefiniteFull, "DISPATCH"));
        assertTrue(LaborNoticeServiceImpl.explanationRightRequired(condition(true, false), "GENERAL"));
        assertTrue(LaborNoticeServiceImpl.explanationRightRequired(condition(false, true), "GENERAL"));

        String dispatchText = text(generator.buildLaborConditionNotice(
                indefiniteFull, List.of(), "確認用要員", "確認用株式会社", "東京都",
                "DISPATCH", true, false));
        assertTrue(dispatchText.contains("説明を求めることができる"), dispatchText);
        assertTrue(dispatchText.contains("人事部長"), dispatchText);
    }

    @Test
    void 確定済みの版に残った自動作成の注記は通知書に出ず元の備考だけが出る() {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new com.ses.config.PdfProperties()));

        LaborCondition withNote = condition(false, false);
        withNote.setRemarks("本人の備考\n" + RevertDraftNote.TEXT);
        String text = text(generator.buildLaborConditionNotice(
                withNote, List.of(), "確認用要員", "確認用株式会社", "東京都",
                "GENERAL", false, false));
        assertTrue(text.contains("その他=本人の備考"), text);
        assertFalse(text.contains("【自動作成】"), text);
        assertFalse(text.contains("内容を確認して確定してください"), text);

        // 注記だけの備考なら「その他」の行自体を出さない。
        LaborCondition noteOnly = condition(false, false);
        noteOnly.setRemarks(RevertDraftNote.TEXT);
        String noteOnlyText = text(generator.buildLaborConditionNotice(
                noteOnly, List.of(), "確認用要員", "確認用株式会社", "東京都",
                "GENERAL", false, false));
        assertFalse(noteOnlyText.contains("その他="), noteOnlyText);
        assertFalse(noteOnlyText.contains("【自動作成】"), noteOnlyText);
    }

    @Test
    void PDFが生成できる() {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new com.ses.config.PdfProperties()));
        byte[] pdf = generator.toPdf(generator.buildLaborConditionNotice(
                condition(true, false), List.of(), "確認用要員", "確認用株式会社", "東京都",
                "GENERAL", true, true), null, "見本");
        assertTrue(pdf.length > 1000);
        assertTrue(new String(pdf, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)
                .startsWith("%PDF"));
    }

    @Test
    void 無期の契約期間に疑問符を出さず未入力の選択肢に丸を付けない() {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new com.ses.config.PdfProperties()));
        LaborCondition c = condition(false, false);
        c.setContractStartDate(LocalDate.of(2026, 10, 1));
        c.setRenewalType(null);
        c.setRenewalLimitType(null);
        c.setRenewalLimitValue(null);
        c.setSpecialExceptionType(null);
        String text = text(generator.buildLaborConditionNotice(
                c, List.of(), "確認用要員", "確認用株式会社", "東京都", "GENERAL", false, false));
        assertTrue(text.contains("契約期間=2026年10月1日（木） 〜"), text);
        assertFalse(text.contains("〜 ?"), text);
        assertTrue(text.contains("更新上限の有無=・無／・有"), text);
        assertTrue(text.contains("有期労働契約の特例=・高度専門職／・定年後再雇用／・該当なし"), text);
        // 明示的に選んだ「無」「該当なし」には○が付く。
        c.setRenewalLimitType("NONE");
        c.setSpecialExceptionType("NONE");
        String selected = text(generator.buildLaborConditionNotice(
                c, List.of(), "確認用要員", "確認用株式会社", "東京都", "GENERAL", false, false));
        assertTrue(selected.contains("更新上限の有無=○無／・有"), selected);
        assertTrue(selected.contains("○該当なし"), selected);
    }

    @Test
    void 指紋は確定後の適用終了日と候補者から要員への結び付けで変わらない() {
        LaborCondition c = condition(true, false);
        c.setId(10L);
        c.setCandidateId(20L);
        String before = LaborNoticeServiceImpl.conditionHash(c);
        c.setEffectiveTo(LocalDate.of(2027, 3, 31));
        c.setEngineerId(30L);
        assertEquals(before, LaborNoticeServiceImpl.conditionHash(c));
        c.setWageAmount(new BigDecimal("410000"));
        assertFalse(before.equals(LaborNoticeServiceImpl.conditionHash(c)));
    }

    @Test
    void 交付の鍵は見本状態と様式の版で変わる() {
        // #1436
        String sample = LaborNoticeServiceImpl.deliveryBusinessKey(10L, "GENERAL", "hash", 1, true);
        assertEquals(sample,
                LaborNoticeServiceImpl.deliveryBusinessKey(10L, "GENERAL", "hash", 1, true));
        assertFalse(sample.equals(
                LaborNoticeServiceImpl.deliveryBusinessKey(10L, "GENERAL", "hash", 1, false)),
                "確認日を入れた後は別の鍵になる");
        assertFalse(sample.equals(
                LaborNoticeServiceImpl.deliveryBusinessKey(10L, "GENERAL", "hash", 2, true)),
                "様式の版を変えたら別の鍵になる");
    }

    @Test
    void 宛先メールの形式検査() {
        assertTrue(LaborNoticeServiceImpl.isValidEmail("worker@example.com"));
        assertFalse(LaborNoticeServiceImpl.isValidEmail("abc"));
        assertFalse(LaborNoticeServiceImpl.isValidEmail("worker@example"));
        assertFalse(LaborNoticeServiceImpl.isValidEmail("worker @example.com"));
        assertFalse(LaborNoticeServiceImpl.isValidEmail(null));
    }
}
