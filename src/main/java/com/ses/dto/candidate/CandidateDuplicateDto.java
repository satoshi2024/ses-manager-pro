package com.ses.dto.candidate;

import java.util.List;

/**
 * 候補者の重複候補（#1149）。登録前の警告表示に必要な最小限だけを返す。
 * matchedBy は EMAIL / PHONE のいずれか（両方当たれば両方）。
 */
public record CandidateDuplicateDto(Long id, String name, String contactEmail, String contactPhone,
                                    String currentStage, List<String> matchedBy) {
}
