package com.ses.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Customer;
import com.ses.entity.Document;
import com.ses.entity.DocumentLink;
import com.ses.entity.Quotation;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.MenuAccessService;
import com.ses.service.security.QuotationScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 業務の画面と同じ人にだけ見せる文書の規則（#1507）。文書台帳の一覧・詳細（{@code DocumentServiceImpl}）と
 * ダウンロード（{@code FileScopeValidationService}）が、どれもこの1か所で判定する。一覧に出る文書は必ず開け、
 * 開けない文書は一覧に出ない。
 *
 * <p>元の業務画面を開けること（{@link MenuAccessService}）と、紐付く業務データが閲覧者の範囲内にあることの
 * 両方を満たす人が、閲覧とダウンロードだけできる。法的ホールドと廃棄申請は管理者だけに限る。
 * 管理者はこの規則の対象外（従来どおり全て見える）。</p>
 */
@Component
@RequiredArgsConstructor
public class LinkedDocumentAccess {

    /** この規則で見せる文書種別と、元の業務データ・画面。 */
    private enum Rule {
        QUOTATION(Set.of("QUOTATION"), "QUOTATION", "/quotation",
                "t_quotation x JOIN m_customer c ON c.id = x.customer_id");

        private final Set<String> documentTypes;
        private final String targetType;
        private final String screenPath;
        /** 業務データ（x）から、tenantを持つ行（c）までの結合。 */
        private final String ownerJoin;

        Rule(Set<String> documentTypes, String targetType, String screenPath, String ownerJoin) {
            this.documentTypes = documentTypes;
            this.targetType = targetType;
            this.screenPath = screenPath;
            this.ownerJoin = ownerJoin;
        }
    }

    private static final String ADMIN_ROLE = "管理者";
    private static final int CHUNK = 500;

    private final MenuAccessService menuAccessService;
    private final DataScopeService dataScopeService;
    private final DocumentLinkMapper documentLinkMapper;
    private final QuotationMapper quotationMapper;
    private final CustomerMapper customerMapper;

    /** この規則が扱う紐付け先か。 */
    public static boolean covers(String targetType) {
        return rule(targetType) != null;
    }

    /** 閲覧とダウンロードだけを開いた種別で、法的ホールド・廃棄申請を管理者に限るもの。 */
    public static boolean isAdminOperatedType(String documentType) {
        return Arrays.stream(Rule.values()).anyMatch(rule -> rule.documentTypes.contains(documentType));
    }

    /** 判定する部品が無い構成で、一覧から外す種別（fail-closed）。 */
    public static Set<String> allRuledDocumentTypes() {
        return Arrays.stream(Rule.values()).flatMap(rule -> rule.documentTypes.stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 現在の利用者には、業務データの範囲に関わらず見せない文書種別。 */
    public Set<String> hiddenDocumentTypes() {
        if (ADMIN_ROLE.equals(SecurityUtils.currentRole())) {
            return Set.of();
        }
        return Arrays.stream(Rule.values()).filter(rule -> !canOpenScreen(rule))
                .flatMap(rule -> rule.documentTypes.stream()).collect(Collectors.toUnmodifiableSet());
    }

    /** 現在の利用者（管理者以外）が、この紐付け先の文書を見てよいか。 */
    public boolean canView(String targetType, Long targetId, String tenantId) {
        Rule rule = rule(targetType);
        return rule != null && targetId != null && canOpenScreen(rule)
                && visibleTargetIds(rule, List.of(targetId), tenantId).contains(targetId);
    }

    /** 範囲の制限がある利用者が、この規則で見てよい文書のID。 */
    public Set<Long> visibleDocumentIds(String tenantId) {
        Set<Long> documentIds = new HashSet<>();
        for (Rule rule : Rule.values()) {
            if (!canOpenScreen(rule)) {
                continue;
            }
            List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                    .select(DocumentLink::getDocumentId, DocumentLink::getTargetId)
                    .eq(DocumentLink::getTenantId, tenantId)
                    .eq(DocumentLink::getTargetType, rule.targetType));
            if (links == null || links.isEmpty()) {
                continue;
            }
            Set<Long> visible = visibleTargetIds(rule, links.stream().map(DocumentLink::getTargetId)
                    .filter(Objects::nonNull).distinct().toList(), tenantId);
            links.stream().filter(link -> visible.contains(link.getTargetId()))
                    .map(DocumentLink::getDocumentId).forEach(documentIds::add);
        }
        return documentIds;
    }

    /**
     * 範囲の制限が無い利用者の一覧から、業務データが削除された・別tenantの文書を外す。
     * 詳細はその文書を開かせないため、一覧にも出さない。
     */
    public void excludeOrphans(LambdaQueryWrapper<Document> wrapper, String tenantId) {
        for (Rule rule : Rule.values()) {
            wrapper.and(w -> w.notIn(Document::getDocumentType, rule.documentTypes)
                    .or().apply("EXISTS (SELECT 1 FROM t_document_link l JOIN " + rule.ownerJoin
                            + " WHERE l.document_id = t_document.id AND l.deleted_flag = 0"
                            + " AND l.target_type = {0} AND x.id = l.target_id AND x.deleted_flag = 0"
                            + " AND c.tenant_id = {1} AND c.deleted_flag = 0)", rule.targetType, tenantId));
        }
    }

    private boolean canOpenScreen(Rule rule) {
        return menuAccessService.canCurrentUserOpenPath(rule.screenPath);
    }

    private Set<Long> visibleTargetIds(Rule rule, List<Long> targetIds, String tenantId) {
        return switch (rule) {
            case QUOTATION -> visibleQuotationIds(targetIds, tenantId);
        };
    }

    /** 見積の表にtenantの列は無いので、顧客のtenantで確かめる。 */
    private Set<Long> visibleQuotationIds(List<Long> ids, String tenantId) {
        List<Quotation> quotations = load(ids, chunk -> quotationMapper.selectList(
                new LambdaQueryWrapper<Quotation>().in(Quotation::getId, chunk)));
        Set<Long> customers = customersInTenant(quotations.stream().map(Quotation::getCustomerId).toList(), tenantId);
        return quotations.stream()
                .filter(quotation -> customers.contains(quotation.getCustomerId()))
                .filter(quotation -> QuotationScope.isVisible(dataScopeService, quotation))
                .map(Quotation::getId).collect(Collectors.toSet());
    }

    private Set<Long> customersInTenant(Collection<Long> customerIds, String tenantId) {
        return load(customerIds, chunk -> customerMapper.selectList(new LambdaQueryWrapper<Customer>()
                .select(Customer::getId).in(Customer::getId, chunk).eq(Customer::getTenantId, tenantId)))
                .stream().map(Customer::getId).collect(Collectors.toSet());
    }

    private static <T> List<T> load(Collection<Long> ids, Function<List<Long>, List<T>> query) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        List<T> rows = new ArrayList<>();
        for (int from = 0; from < distinct.size(); from += CHUNK) {
            List<T> part = query.apply(distinct.subList(from, Math.min(from + CHUNK, distinct.size())));
            if (part != null) {
                rows.addAll(part);
            }
        }
        return rows;
    }

    private static Rule rule(String targetType) {
        return Arrays.stream(Rule.values()).filter(rule -> rule.targetType.equals(targetType))
                .findFirst().orElse(null);
    }
}
