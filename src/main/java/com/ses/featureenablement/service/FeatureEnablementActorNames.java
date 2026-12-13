package com.ses.featureenablement.service;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 画面「機能の開放」の行為者の表示名（#384）。設定の「最後の変更」・履歴の行為者・最後に開いた管理者に、内部の利用者IDではなく
 * 利用者名（氏名があれば添える）を出すための解決で、同じ tenant の利用者だけを引く（他 tenant の名前は出さない）。
 * 論理削除済みの利用者も名前を返し、削除済みであることを添える（誰が変えたかは履歴として確かめられるようにする）。
 * 同じ tenant に見つからない利用者（他 tenant・物理削除済み）は map に入れず、画面は「不明な利用者」と出す。
 */
@Component
public class FeatureEnablementActorNames {

    private final SysUserMapper userMapper;

    public FeatureEnablementActorNames(SysUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /** 行為者の表示名と、論理削除済みか。 */
    public record ActorName(String name, boolean deleted) {
    }

    /** 利用者IDの集まりを表示名に解決する（null・重複は除く。見つからないIDは含めない）。 */
    public Map<Long, ActorName> resolve(String tenantId, Collection<Long> userIds) {
        Set<Long> ids = new LinkedHashSet<>();
        if (userIds != null) {
            for (Long id : userIds) {
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            // 行為者が自動（利用者IDなし）の履歴でも引けるよう、null の key で引いても落ちない map を返す
            return Collections.unmodifiableMap(new LinkedHashMap<>());
        }
        Map<Long, ActorName> names = new LinkedHashMap<>();
        for (SysUser user : userMapper.selectDisplayNamesByIdsAndTenant(ids, tenantId)) {
            names.put(user.getId(), new ActorName(displayName(user),
                    user.getDeletedFlag() != null && user.getDeletedFlag() != 0));
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(names));
    }

    /** 1名だけ解決する（見つからなければ null）。 */
    public ActorName resolve(String tenantId, Long userId) {
        return userId == null ? null : resolve(tenantId, Set.of(userId)).get(userId);
    }

    /** 利用者名（氏名が利用者名と違えば「利用者名（氏名）」）。 */
    static String displayName(SysUser user) {
        String username = user.getUsername() == null ? "" : user.getUsername().strip();
        String realName = user.getRealName() == null ? "" : user.getRealName().strip();
        if (username.isEmpty()) {
            return realName;
        }
        return realName.isEmpty() || realName.equals(username) ? username : username + "（" + realName + "）";
    }
}
