package com.ses.entity;

import com.ses.dto.engineer.EngineerListDto;
import com.ses.dto.engineer.EngineerSaveDto;
import com.ses.dto.quotation.QuotationListDto;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * presentAlwaysFields が Bean プロパティだと BeanUtils.copyProperties が
 * 変更不可ビューをコピー先へ入れ、その後の markPresent の add で
 * UnsupportedOperationException になり一覧・登録・更新APIが500になる
 * （PR #287 3回目レビュー）。setter を生成しないことをここで固定する。
 */
class PresentAlwaysFieldsBeanCopyTest {

    @Test
    void presentAlwaysFieldsにsetterが無い() {
        assertThrows(NoSuchMethodException.class,
                () -> Engineer.class.getMethod("setPresentAlwaysFields", java.util.Set.class));
        assertThrows(NoSuchMethodException.class,
                () -> Quotation.class.getMethod("setPresentAlwaysFields", java.util.Set.class));
        assertThrows(NoSuchMethodException.class,
                () -> Asset.class.getMethod("setPresentAlwaysFields", java.util.Set.class));
    }

    @Test
    void 要員一覧へのコピーで例外にならず出現記録も壊れない() {
        Engineer eng = new Engineer();
        eng.setFullName("コピー検証太郎");
        eng.setPrefecture("東京都");
        eng.setExpectedUnitPrice(new BigDecimal("800000"));

        EngineerListDto dto = new EngineerListDto();
        assertDoesNotThrow(() -> BeanUtils.copyProperties(eng, dto));
        assertEquals("東京都", dto.getPrefecture());
        // コピー後も setter 経由の出現記録が動く（変更不可Setが入っていない）
        assertDoesNotThrow(() -> dto.setPrefecture(null));
        assertTrue(dto.getPresentAlwaysFields().contains("prefecture"));
    }

    @Test
    void 要員登録DTOからのコピーで例外にならない() {
        EngineerSaveDto dto = new EngineerSaveDto();
        dto.setFullName("コピー検証次郎");
        dto.setPrefecture(null);

        Engineer engineer = new Engineer();
        assertDoesNotThrow(() -> BeanUtils.copyProperties(dto, engineer));
        engineer.resetPresentAlwaysFields(dto.getPresentAlwaysFields());
        assertTrue(engineer.getPresentAlwaysFields().contains("prefecture"));
        assertDoesNotThrow(() -> engineer.setExpectedUnitPrice(null));
    }

    @Test
    void 見積一覧へのコピーで例外にならず出現記録も壊れない() {
        Quotation q = new Quotation();
        q.setCustomerId(1L);
        q.setTitle("コピー検証見積");
        q.setRemarks("備考");

        QuotationListDto dto = new QuotationListDto();
        assertDoesNotThrow(() -> BeanUtils.copyProperties(q, dto));
        assertEquals("備考", dto.getRemarks());
        assertDoesNotThrow(() -> dto.setRemarks(null));
        assertTrue(dto.getPresentAlwaysFields().contains("remarks"));
    }

    @Test
    void 資産へのコピーで例外にならず出現記録も壊れない() {
        Asset source = new Asset();
        source.setAssetName("コピー検証端末");
        source.setPurchasePrice(new BigDecimal("150000"));

        Asset copy = new Asset();
        assertDoesNotThrow(() -> BeanUtils.copyProperties(source, copy));
        assertEquals("コピー検証端末", copy.getAssetName());
        assertDoesNotThrow(() -> copy.setPurchasePrice(null));
        assertTrue(copy.getPresentAlwaysFields().contains("purchasePrice"));
    }
}
