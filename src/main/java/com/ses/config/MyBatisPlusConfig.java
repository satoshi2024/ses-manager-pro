package com.ses.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.injector.ISqlInjector;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.common.mybatis.AppendOnlySqlInjector;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * MyBatis-Plus 設定クラス
 * ページネーションプラグインと自動フィールド入力ハンドラーを登録する
 */
@Configuration
public class MyBatisPlusConfig {

    /**
     * MyBatis-Plus インターセプター設定
     * ページネーション機能を有効化する
     *
     * @return MybatisPlusInterceptor インターセプターインスタンス
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // MySQL用ページネーションプラグインを追加
        PaginationInnerInterceptor paginationInterceptor = new PaginationInnerInterceptor(DbType.MYSQL);
        // MI-21: ページネーションの最大件数制限を1000件に設定（大表保護のため）
        paginationInterceptor.setMaxLimit(1000L);
        interceptor.addInnerInterceptor(paginationInterceptor);
        // 組織・原価部門・予算など、version列を持つ更新対象の競合を検出する。
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        return interceptor;
    }

    /**
     * メタオブジェクトハンドラー
     * エンティティの作成日時・更新日時を自動設定する
     *
     * @return MetaObjectHandler ハンドラーインスタンス
     */
    @Bean
    public MetaObjectHandler metaObjectHandler() {
        return new AutoFillMetaObjectHandler();
    }

    /**
     * SQL injector。追記専用のmapper（{@link AppendOnlyMapper} を継承するもの）には更新・削除の文を注入せず、
     * それ以外のmapperには既定と同じ文を注入する（MyBatis-Plusの自動設定がこのbeanを使う）。
     *
     * @return AppendOnlySqlInjector インスタンス
     */
    @Bean
    public ISqlInjector sqlInjector() {
        return new AppendOnlySqlInjector();
    }

    /**
     * 自動フィールド入力ハンドラー内部クラス
     * INSERT時にcreatedAt・updatedAt・createdByを設定
     * UPDATE時にupdatedAtを設定
     */
    public static class AutoFillMetaObjectHandler implements MetaObjectHandler {

        /**
         * {@code created_at}・{@code updated_at} に書く時刻（JVM の既定時刻帯の現地時刻。{@link LocalDateTime#now()} と同じ値）。
         * これらの列と比べる境界（DSAR の孤児清掃の猶予等）は、DB の時計（{@code LOCALTIMESTAMP}）や Asia/Tokyo 固定の
         * {@code Clock} bean の現地時刻ではなく、この値から計算して SQL へ渡す。書いた時計と比べる時計を同じにし、JVM・DB・業務の
         * 時刻帯が違っても猶予が縮まない・負にならないようにするため（NF07-A2b review P3-A）。
         *
         * @param clock 現在の瞬間の源（本番は system の時計。test は固定値に差し替える。時刻帯は使わない）
         * @return {@code clock} の瞬間を JVM の既定時刻帯で表した現地時刻
         */
        public static LocalDateTime rowTimestamp(Clock clock) {
            return LocalDateTime.ofInstant(clock.instant(), ZoneId.systemDefault());
        }

        /**
         * INSERT時の自動フィールド入力処理
         * 作成日時・更新日時に現在日時を設定し、登録者IDにログイン中ユーザーを設定する。
         * strictInsertFillは対象フィールド（@TableField(fill=INSERT)）が未設定(null)の場合のみ
         * 値を埋めるため、コントローラー側で明示設定済みの値は上書きしない。
         * バッチ等の非リクエスト文脈ではcurrentUserId()がnullを返すため、その場合は何も設定されない。
         *
         * @param metaObject メタオブジェクト
         */
        @Override
        public void insertFill(MetaObject metaObject) {
            LocalDateTime now = rowTimestamp(Clock.systemUTC());
            this.strictInsertFill(metaObject, "createdAt", LocalDateTime.class, now);
            this.strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, now);
            // background workerはSecurityContextに残った人間ユーザーを監査主体へ流用しない。
            Long humanUserId = ExecutionActorContext.resolve().humanUserId();
            if (metaObject.hasSetter("createdBy")) {
                Class<?> createdByType = metaObject.getSetterType("createdBy");
                if (Long.class.equals(createdByType) || long.class.equals(createdByType)) {
                    this.strictInsertFill(metaObject, "createdBy", Long.class, humanUserId);
                } else if (String.class.equals(createdByType) && humanUserId != null) {
                    this.strictInsertFill(metaObject, "createdBy", String.class, String.valueOf(humanUserId));
                }
            }
        }

        /**
         * UPDATE時の自動フィールド入力処理
         * 更新日時に現在日時を設定する。
         *
         * <p>{@code strictUpdateFill} は対象フィールドが null のときだけ埋めるため、
         * DB から読んだエンティティ（{@code updatedAt} に読んだ値が入っている）を
         * そのまま {@code updateById} すると古い値が書き戻され、行が変わっても
         * {@code updated_at} が進まなかった（#886: 契約の稼働開始・解約・夜間処理で
         * 要員の状態が変わっても進まない）。そのため、永続化対象の
         * {@code updatedAt}（LocalDateTime）は既存値の有無によらず現在時刻で上書きする。
         * {@code @TableField(fill = INSERT_UPDATE)} の有無は問わない。基底クラスを
         * 継承せず {@code updatedAt} に fill 指定が無いエンティティ（請求・勤怠等）も
         * 読んだ値を書き戻すと DB の {@code ON UPDATE CURRENT_TIMESTAMP} が効かず
         * 同じ問題になるためである。{@code exist = false} の {@code updatedAt}
         * （列が無いテーブル）は対象にしない。
         *
         * <p>意図的に {@code updated_at} を保持する経路（認可 epoch の増分等）は
         * {@code updated_at = updated_at} の個別 SQL で行っており、このハンドラーを
         * 経由しないため影響しない。楽観ロックは {@code version} 列が担い、
         * {@code updated_at} を競合条件に使う経路は無い。
         *
         * @param metaObject メタオブジェクト
         */
        @Override
        public void updateFill(MetaObject metaObject) {
            com.baomidou.mybatisplus.core.metadata.TableInfo tableInfo = findTableInfo(metaObject);
            if (tableInfo == null) {
                return;
            }
            boolean hasPersistentUpdatedAt = tableInfo.getFieldList().stream()
                    .anyMatch(field -> "updatedAt".equals(field.getProperty())
                            && LocalDateTime.class.equals(field.getPropertyType()));
            if (hasPersistentUpdatedAt) {
                setFieldValByName("updatedAt", rowTimestamp(Clock.systemUTC()), metaObject);
            }
        }
    }
}
