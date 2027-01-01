package com.ses.crm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.crm.LeadConversionDto;
import com.ses.dto.crm.LeadSaveRequest;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.entity.Lead;
import com.ses.entity.Opportunity;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.OpportunityMapper;
import com.ses.service.LeadService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** T051対象限定テスト: leadの重複候補、可視性、顧客・商機転換の冪等性を検証する。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@WithMockUser(username = "admin", roles = "管理者")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@com.ses.test.EnableDefaultTenantTestContext
class LeadServiceIntegrationTest {
    @Autowired private LeadService leadService;
    @Autowired private CustomerMapper customerMapper;
    @Autowired private CustomerContactMapper contactMapper;
    @Autowired private OpportunityMapper opportunityMapper;
    @Autowired private com.ses.mapper.LeadMapper leadMapper;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void duplicateCandidatesAreWarningsOnlyAndDoNotMerge() {
        LeadSaveRequest first = request("重複候補社", "contact@example.com");
        Lead created = leadService.create(first);
        List<Lead> candidates = leadService.duplicateCandidates("重複候補社", "contact@example.com", null, null);
        assertEquals(1, candidates.size());
        assertEquals(created.getId(), candidates.get(0).getId());
        assertEquals(1, leadService.list(null, null).size(), "候補表示だけでは自動統合しない");
    }

    @Test
    void duplicateCandidatesNormalizeWhitespacePhoneSymbolsAndDoNotDropOlderRows() {
        Lead original = leadService.create(request("株式会社テスト", "0312345678"));
        for (int i = 0; i < 101; i++) {
            leadService.create(request("別会社" + i, "0900000" + String.format("%04d", i)));
        }

        List<Lead> candidates = leadService.duplicateCandidates("株 式会社テスト", null,
                "03-1234-5678", null);

        assertEquals(1, candidates.size());
        assertEquals(original.getId(), candidates.get(0).getId());
    }

    @Test
    void duplicateCandidatesAreBoundedAtSqlBoundary() {
        for (int i = 0; i < 25; i++) {
            leadService.create(request("有界候補社", "bounded" + i + "@example.com"));
        }

        List<Lead> candidates = leadService.duplicateCandidates("有界候補社", null, null, null);

        assertEquals(20, candidates.size(), "重複候補はSQL境界で最大20件に制限するはず");
    }

    /** #1594: 転換済のリードも削除でき、作った顧客は残る。版が違えば拒否する。 */
    @Test
    void 転換済リードを削除しても顧客は残る() {
        Lead lead = leadService.create(request("削除対象社", "delete@lead.example"));
        LeadConversionDto converted = leadService.convert(lead.getId(), lead.getVersion());
        Integer version = leadService.getVisible(lead.getId()).getVersion();
        org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                () -> leadService.delete(lead.getId(), version + 1));

        leadService.delete(lead.getId(), version);

        org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                () -> leadService.getVisible(lead.getId()));
        org.junit.jupiter.api.Assertions.assertNotNull(customerMapper.selectById(converted.getCustomerId()));
    }

    @Test
    void conversionCreatesCustomerContactAndOpportunityIdempotently() {
        Lead lead = leadService.create(request("転換対象社", "sales@convert.example"));
        LeadConversionDto first = leadService.convert(lead.getId(), lead.getVersion());
        LeadConversionDto second = leadService.convert(lead.getId(), 1);

        assertEquals(first.getCustomerId(), second.getCustomerId());
        assertEquals(first.getOpportunityId(), second.getOpportunityId());
        assertEquals(1, customerMapper.selectCount(new LambdaQueryWrapper<Customer>().eq(Customer::getId, first.getCustomerId())));
        assertEquals(1, contactMapper.selectCount(new LambdaQueryWrapper<CustomerContact>().eq(CustomerContact::getCustomerId, first.getCustomerId())));
        assertEquals(1, opportunityMapper.selectCount(new LambdaQueryWrapper<Opportunity>().eq(Opportunity::getId, first.getOpportunityId())));
    }

    /** 転換先の片方だけが残った転換済リードの再転換で、既にある顧客・商機を二重に作らない（#1793）。 */
    @Test
    void conversionReusesTheExistingSideAndCreatesOnlyTheMissingOne() {
        Lead lead = leadService.create(request("再転換社", "sales@reconvert.example"));
        LeadConversionDto first = leadService.convert(lead.getId(), lead.getVersion());

        leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                .eq("id", lead.getId()).set("converted_opportunity_id", null));
        LeadConversionDto second = leadService.convert(lead.getId(), leadService.getVisible(lead.getId()).getVersion());
        assertEquals(first.getCustomerId(), second.getCustomerId(), "顧客は既にあるものを使う");
        org.junit.jupiter.api.Assertions.assertNotEquals(first.getOpportunityId(), second.getOpportunityId());
        assertEquals(1, contactMapper.selectCount(new LambdaQueryWrapper<CustomerContact>()
                .eq(CustomerContact::getCustomerId, first.getCustomerId())), "担当者を二重に作らない");

        leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                .eq("id", lead.getId()).set("converted_customer_id", null));
        LeadConversionDto third = leadService.convert(lead.getId(), leadService.getVisible(lead.getId()).getVersion());
        assertEquals(second.getCustomerId(), third.getCustomerId(), "商機の顧客を使う");
        assertEquals(second.getOpportunityId(), third.getOpportunityId());
        assertEquals(1, customerMapper.selectCount(new LambdaQueryWrapper<Customer>()
                .eq(Customer::getCompanyName, "再転換社")));
    }

    @Test
    void duplicateCandidatesDistinguishEmailSymbolsButIgnoreCaseAndSurroundingSpaces() {
        Lead hyphen = leadService.create(request("QA11-リード会社", "qa11-lead@example.com"));
        assertEquals("qa11-lead@example.com", leadMapper.selectById(hyphen.getId()).getContactEmailNormalized(),
                "emailキーはハイフンを除去しない");

        assertTrue(leadService.duplicateCandidates("QA11-別会社", "qa11lead@example.com", null, null).isEmpty(),
                "ハイフンの有無が違う別アドレスは重複候補にしない");
        List<Lead> same = leadService.duplicateCandidates("QA11-別会社", "  QA11-Lead@Example.com ", null, null);
        assertEquals(1, same.size());
        assertEquals(hyphen.getId(), same.get(0).getId());
    }

    @Test
    void duplicateCandidatesStillMatchLegacyEmailKeysByActualAddress() {
        Lead legacy = leadService.create(request("旧キー社", "old-key@example.com"));
        Lead other = leadService.create(request("旧キー別社", "oldkey@example.com"));
        // #538 以前の保存規則（記号除去）で保存された行を再現する
        for (Lead lead : List.of(legacy, other)) {
            leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                    .eq("id", lead.getId()).set("contact_email_normalized", "oldkey@example.com"));
        }

        List<Lead> candidates = leadService.duplicateCandidates("新規社", "OLD-KEY@example.com", null, null);

        assertEquals(1, candidates.size());
        assertEquals(legacy.getId(), candidates.get(0).getId());
    }

    @Test
    void duplicateCandidatesLegacyKeyRowsDoNotCrowdOutTrueDuplicate() {
        // 旧キー（記号除去）が同じ別アドレスの行が20件を超えても、実アドレスが
        // 一致する真の重複（より古い行）が候補から押し出されないこと。
        Lead trueDuplicate = leadService.create(request("真重複社", "old-key@example.com"));
        java.util.List<Long> falseIds = new java.util.ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            Lead falseCandidate = leadService.create(
                    request("別アドレス社" + i, "o" + "-".repeat(i) + "ldkey@example.com"));
            falseIds.add(falseCandidate.getId());
        }
        // #538 以前の保存規則（記号除去）で保存された行を再現する
        leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                .eq("id", trueDuplicate.getId()).set("contact_email_normalized", "oldkey@example.com"));
        for (Long falseId : falseIds) {
            leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                    .eq("id", falseId).set("contact_email_normalized", "oldkey@example.com"));
        }

        List<Lead> candidates = leadService.duplicateCandidates("新規社", "old-key@example.com", null, null);

        assertEquals(1, candidates.size());
        assertEquals(trueDuplicate.getId(), candidates.get(0).getId());
    }

    /** #1555: 編集で「転換済」に変えることはできない（転換済は convert() だけが付ける）。 */
    @Test
    void updateCannotMarkLeadConvertedWithoutConversion() {
        Lead lead = leadService.create(request("編集転換社", "edit-convert@example.com"));
        LeadSaveRequest toProgress = request("編集転換社", "edit-convert@example.com");
        toProgress.setStatus("対応中");
        toProgress.setVersion(lead.getVersion());
        Lead progress = leadService.update(lead.getId(), toProgress);

        LeadSaveRequest toConverted = request("編集転換社", "edit-convert@example.com");
        toConverted.setStatus("転換済");
        toConverted.setVersion(progress.getVersion());
        var exception = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> leadService.update(lead.getId(), toConverted));
        assertEquals(400, exception.getCode());
        Lead after = leadMapper.selectById(lead.getId());
        assertEquals("対応中", after.getStatus());
        assertNull(after.getConvertedCustomerId());
        assertNull(after.getConvertedOpportunityId());
    }

    /** #1555: 修正前にできた転換先の無い「転換済」リードは、転換操作で顧客・商機を作って直せる。 */
    @Test
    void orphanConvertedLeadCanStillBeConverted() {
        Lead lead = leadService.create(request("孤児転換社", "orphan-convert@example.com"));
        leadMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Lead>()
                .eq("id", lead.getId()).set("status", "転換済"));

        LeadConversionDto result = leadService.convert(lead.getId(), lead.getVersion());

        assertNotNull(result.getCustomerId());
        assertNotNull(result.getOpportunityId());
        Lead after = leadMapper.selectById(lead.getId());
        assertEquals(result.getCustomerId(), after.getConvertedCustomerId());
        assertEquals(result.getOpportunityId(), after.getConvertedOpportunityId());
    }

    private LeadSaveRequest request(String company, String email) {
        LeadSaveRequest request = new LeadSaveRequest();
        request.setCompanyName(company);
        request.setContactName("担当者");
        request.setContactEmail(email);
        request.setSource("Web");
        return request;
    }
}
