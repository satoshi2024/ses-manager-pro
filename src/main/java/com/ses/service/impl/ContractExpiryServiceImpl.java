package com.ses.service.impl;

import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.ContractExpiryService;
import com.ses.service.ContractService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.NotificationFallbackPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * 終了日を過ぎた稼動中契約を「終了」へ遷移させる（#1219）。
 *
 * <p>解約契約には解約日の翌日に要員を Bench へ戻す日次バッチ
 * （{@code CancelledContractEngineerStatusScheduler}）があったが、通常の満了には
 * 同等の処理が無く、終了日を過ぎても契約・要員とも「稼動中」のまま残っていた。
 * ダッシュボードの稼働率は日付で計算されるため下がるのに、待機数は要員状態に
 * 依存して増えず、数字が食い違っていた。
 *
 * <p>判断（#1219）:
 * <ul>
 *   <li>更新判断 {@code CONTINUE}（継続確定）や {@code auto_renew=1} だけでは
 *       終了日は延びない。継続するなら終了日を延ばすか更新ドラフトを作るのが
 *       前提であり、どちらも無いまま終了日を過ぎた契約は満了として終了させる。
 *       自動更新ドラフトは終了30日前から生成されるため、通常は確定待ちドラフトの
 *       除外で守られる。</li>
 *   <li>確定待ち（準備中）の更新ドラフトがある契約は終了させない。確定で後続契約が
 *       稼動を引き継ぐまでの間、要員を Bench に落とさないため。ドラフトが解約・削除
 *       されれば翌日のバッチで終了する。確定待ちのまま放置された契約は
 *       {@code CONTRACT_END} の終了日超過通知（月次）で知らせる。</li>
 *   <li>遷移は手動の「終了」と同じ {@link ContractService#changeStatus} を通す。
 *       実終了日は元の終了日のまま（前倒ししない）で、要員の Bench 判定
 *       （{@code releaseIfIdle}: 他の稼動中契約・進行中提案・解約期間内契約があれば
 *       Bench にしない）、待遇情報の保存期限、staffing 同期も手動遷移と揃う。</li>
 *   <li>自動終了したことは担当営業（居なければ管理者）へ {@code CONTRACT_END} で
 *       知らせる。手動で終了させた契約には出さない（操作した本人が知っているため）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractExpiryServiceImpl implements ContractExpiryService {

    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final ContractService contractService;
    private final NotificationFallbackPublisher fallbackPublisher;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean expireIfEnded(Long contractId, LocalDate today) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 行ロックを取ってから再判定する。候補選定後に終了日が延長された・
        // 更新ドラフトが作られた・手動で終了/解約された契約を巻き込まない。
        Contract contract = contractMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null
                || !StatusConstants.CONTRACT_ACTIVE.equals(contract.getStatus())
                || contract.getEndDate() == null
                || !contract.getEndDate().isBefore(today)) {
            return false;
        }
        if (contractMapper.countPendingRenewalDraftsForTenant(contractId, tenantId) > 0) {
            log.info("確定待ちの更新ドラフトがあるため自動終了しません: contractId={} endDate={}",
                    contractId, contract.getEndDate());
            return false;
        }
        // 実終了日として元の終了日を明示する（changeStatus の日付未指定時の
        // 「承認日と元の終了日の早い方」補正で終了日が動かないようにする）。
        contractService.changeStatus(contractId, StatusConstants.CONTRACT_ENDED, contract.getEndDate());
        log.info("終了日を過ぎた契約を自動終了しました: contractId={} engineerId={} endDate={}",
                contractId, contract.getEngineerId(), contract.getEndDate());
        notifyEnded(contract, tenantId);
        return true;
    }

    /** 自動終了の通知。担当営業が解決できなければ管理者へ（#1219）。 */
    private void notifyEnded(Contract contract, String tenantId) {
        String name = engineerName(contract.getEngineerId(), tenantId);
        String dedupeKey = "CONTRACT_END:" + contract.getId() + ":" + contract.getEndDate() + ":ended";
        String message = "[\"notification.msg.CONTRACT_ENDED\", \"" + name + "\", \""
                + contract.getEndDate() + "\"]";
        fallbackPublisher.publishToUserOrAdmins(contract.getSalesUserId(), "CONTRACT_END",
                "稼動終了", message, NotificationLinks.contract(contract.getId()), dedupeKey, "contract");
    }

    private String engineerName(Long engineerId, String tenantId) {
        if (engineerId == null) {
            return "不明";
        }
        Engineer engineer = engineerMapper.selectByIdForTenant(engineerId, tenantId);
        if (engineer == null) {
            return "不明";
        }
        return engineer.getInitialName() != null && !engineer.getInitialName().isEmpty()
                ? engineer.getInitialName() : engineer.getFullName();
    }
}
