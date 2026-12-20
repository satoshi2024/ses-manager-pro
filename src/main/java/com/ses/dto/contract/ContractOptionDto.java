package com.ses.dto.contract;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 契約選択プルダウンの選択肢（#738）。
 *
 * <p>{@code name} は従来の連結表示（契約番号 - ステータス / 顧客名 / 要員名）を互換のため残し、
 * 画面は構造化フィールドから組み立ててステータスだけ表示言語へ写す。
 */
@Data
@NoArgsConstructor
public class ContractOptionDto {
    private Long id;
    private String name;
    private String contractNo;
    /** DBの日本語ステータス値（表示時に {@code enum.contractStatus} へ写す）。 */
    private String status;
    private String customerName;
    private String engineerName;
}
