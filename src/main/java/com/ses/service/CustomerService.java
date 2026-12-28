package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.Customer;

import java.io.Serializable;
import java.util.Set;

/**
 * 顧客サービスインターフェース
 */
public interface CustomerService extends IService<Customer> {

    /**
     * 楽観ロック付き更新。version 未指定・競合時は 409。
     * 存在しない ID は 404（競合を 404 に落とさない）。
     */
    boolean updateWithOptimisticLock(Customer customer);

    /** 顧客を登録し、担当者名があれば主担当として同じ transaction で登録する。電話番号だけの入力は受け付けない。 */
    boolean saveWithPrimaryContact(Customer customer, String contactName, String contactPhone);

    Page<Customer> pageForTenant(Page<Customer> page, String tenantId, Set<Long> customerIds,
                                 String companyName, String commercialFlow, String trustLevel);

    Customer getByIdForTenant(Long customerId, String tenantId);

    boolean removeById(Serializable id, Integer expectedVersion);
}
