package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.entity.EngineerCareer;

public interface EngineerCareerService extends IService<EngineerCareer> {

    /**
     * HR画面からの経歴登録（#1692）。要員行をロックしてから保存し、
     * 職務経歴変更申請の承認（全件差し替え）と直列化する。要員が無ければ404。
     */
    boolean saveForEngineer(Long engineerId, EngineerCareer career);

    /** HR画面からの経歴更新（#1692）。要員行ロック内で所有確認してから更新する。 */
    boolean updateForEngineer(Long engineerId, Long careerId, EngineerCareer career);

    /** HR画面からの経歴削除（#1692）。要員行ロック内で所有確認してから削除する。 */
    boolean removeForEngineer(Long engineerId, Long careerId);
}
