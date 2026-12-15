package com.ses.service.integration;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ExternalMapping;
import com.ses.service.integration.impl.ExternalMappingServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** #604: マッピングの64文字超過を500でなく400にする回帰テスト。 */
class ExternalMappingLengthIssue604Test {

    private final ExternalMappingServiceImpl service = new ExternalMappingServiceImpl(
            mock(IntegrationConnectionService.class), mock(ApplicationContext.class));

    @Test
    void 内部キー外部ID外部コードの65文字は400() {
        String tooLong = "x".repeat(65);
        for (ExternalMapping mapping : java.util.List.of(
                mapping(tooLong, "1001", "売上高"),
                mapping("SALES_DEFAULT", tooLong, "売上高"),
                mapping("SALES_DEFAULT", "1001", tooLong))) {
            assertThatThrownBy(() -> service.saveOrUpdateMapping(mapping))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("error.accounting.mappingTooLong")
                    .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        }
    }

    private static ExternalMapping mapping(String internalCode, String externalId, String externalCode) {
        return ExternalMapping.builder().connectionId(1L).objectType("ACCOUNT_SALES")
                .internalCode(internalCode).externalId(externalId).externalCode(externalCode).build();
    }
}
