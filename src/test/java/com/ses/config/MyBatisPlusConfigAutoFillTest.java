package com.ses.config;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.entity.AiLog;
import com.ses.entity.Engineer;
import com.ses.entity.Invoice;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * #886: DB から読んだエンティティをそのまま updateById する経路（契約の稼働開始・
 * 解約・夜間処理による要員状態の変更等）でも updated_at が更新時刻へ進むこと。
 * strictUpdateFill は null のときだけ埋めるため、読んだ古い値が書き戻されていた。
 */
class MyBatisPlusConfigAutoFillTest {

    private static final LocalDateTime OLD = LocalDateTime.of(2026, 12, 19, 11, 56, 33);

    private final MyBatisPlusConfig.AutoFillMetaObjectHandler handler =
            new MyBatisPlusConfig.AutoFillMetaObjectHandler();

    @BeforeAll
    static void initializeTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Engineer.class);
        TableInfoHelper.initTableInfo(assistant, Invoice.class);
        TableInfoHelper.initTableInfo(assistant, AiLog.class);
    }

    @Test
    void updateFill_overwritesLoadedUpdatedAt_whenEngineerStatusChanges() {
        Engineer engineer = new Engineer();
        engineer.setId(4L);
        engineer.setStatus("Bench");
        engineer.setCreatedAt(OLD);
        engineer.setUpdatedAt(OLD);
        // 契約の稼働開始で状態だけを変えて updateById する経路を模す
        engineer.setStatus("稼動中");

        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        handler.updateFill(metaObject(engineer));
        LocalDateTime after = LocalDateTime.now().plusSeconds(1);

        assertNotNull(engineer.getUpdatedAt());
        assertFalse(engineer.getUpdatedAt().isBefore(before), "updatedAt が現在時刻へ進むこと");
        assertFalse(engineer.getUpdatedAt().isAfter(after), "updatedAt が現在時刻付近であること");
        assertEquals(OLD, engineer.getCreatedAt(), "createdAt は変えないこと");
    }

    @Test
    void updateFill_fillsUpdatedAt_whenNull() {
        Engineer engineer = new Engineer();
        engineer.setId(4L);
        engineer.setUpdatedAt(null);

        handler.updateFill(metaObject(engineer));

        assertNotNull(engineer.getUpdatedAt());
    }

    @Test
    void updateFill_overwritesLoadedUpdatedAt_evenWithoutFillAnnotation() {
        // 基底クラスを継承せず updatedAt に fill 指定が無いエンティティも同型
        Invoice invoice = new Invoice();
        invoice.setId(1L);
        invoice.setUpdatedAt(OLD);

        handler.updateFill(metaObject(invoice));

        assertNotNull(invoice.getUpdatedAt());
        assertFalse(invoice.getUpdatedAt().equals(OLD), "読んだ古い値が書き戻されないこと");
    }

    @Test
    void updateFill_doesNotTouchNonPersistentUpdatedAt() {
        // t_ai_log には updated_at 列が無く exist = false のため対象外
        AiLog aiLog = new AiLog();
        aiLog.setId(1L);
        aiLog.setUpdatedAt(OLD);

        handler.updateFill(metaObject(aiLog));

        assertEquals(OLD, aiLog.getUpdatedAt());
    }

    private static MetaObject metaObject(Object entity) {
        return SystemMetaObject.forObject(entity);
    }
}
