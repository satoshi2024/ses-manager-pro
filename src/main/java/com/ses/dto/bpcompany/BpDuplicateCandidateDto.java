package com.ses.dto.bpcompany;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * BP会社の重複候補（#317）。警告表示に必要な最小限だけを返す。
 * matchedBy は NAME / CORPORATE_NUMBER / INVOICE_NUMBER のいずれか。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BpDuplicateCandidateDto {
    private Long id;
    private String legalName;
    private String status;
    private List<String> matchedBy;
}
