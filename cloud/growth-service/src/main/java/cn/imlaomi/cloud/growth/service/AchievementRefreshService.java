package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.dto.AchievementRefreshResult;
import cn.imlaomi.cloud.growth.dto.AchievementRefreshResult.Item;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.entity.AchievementDefinitionEntity;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在事务外获取可信进度，再逐项执行独立的成就事务，不把整次刷新包成大事务。 */
@Service
public class AchievementRefreshService {

    private final AchievementDefinitionService definitions;
    private final GrowthProgressService progress;
    private final AchievementUnlockService unlocks;

    /** 注入独立 Spring 代理，单项事务返回后才计入本次已确认结果。 */
    public AchievementRefreshService(
        AchievementDefinitionService definitions,
        GrowthProgressService progress,
        AchievementUnlockService unlocks
    ) {
        this.definitions = definitions;
        this.progress = progress;
        this.unlocks = unlocks;
    }

    /** 账号由调用方从已验证的登录上下文取得；进度只从可信提供方获取，失败后不自动重试发奖。 */
    @Transactional(propagation = Propagation.NEVER)
    public AchievementRefreshResult refresh(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        var currentDefinitions = enabledDefinitions();
        var observed = progress.retrieve(account);
        var evaluated = new ArrayList<Item>();
        long awarded = 0;
        for (int index = 0; index < currentDefinitions.size(); index++) {
            var definition = currentDefinitions.get(index);
            cn.imlaomi.cloud.growth.dto.AchievementUnlockResult result;
            try {
                // 独立 Bean 的事务代理正常返回时，本项新事务已经提交。
                result = unlocks.unlock(account, definition.code(), definition.version(), observed);
            } catch (ApiException failure) {
                if (failure.status != 409 && failure.status != 503) throw failure;
                return pending(observed, evaluated, currentDefinitions, index, awarded);
            } catch (DataAccessException | TransactionException | IllegalStateException failure) {
                // 提交异常可能意味着结果未知，不猜测失败、不在本次调用中再次发奖。
                return pending(observed, evaluated, currentDefinitions, index, awarded);
            }
            evaluated.add(new Item(definition.code(), result));
            if (result.status() == Status.UNLOCKED) awarded = Math.addExact(
                awarded,
                result.achievement().rewardCoins()
            );
        }
        return new AchievementRefreshResult(observed, evaluated, List.of(), awarded);
    }

    /** 配置获取或严格校验失败时整批拒绝，不继续以空列表或不完整配置发奖。 */
    private List<AchievementDefinitionEntity> enabledDefinitions() {
        try {
            return definitions.listEnabled();
        } catch (DataAccessException | IllegalStateException failure) {
            throw new ApiException(503, "成就配置暂不可用，请稍后重试");
        }
    }

    /** 从失败项起列出所有待确认编码；前面已确认结果与新增奖励保留且不自动重试。 */
    private AchievementRefreshResult pending(
        AchievementProgress observed,
        List<Item> evaluated,
        List<AchievementDefinitionEntity> definitions,
        int firstPending,
        long awarded
    ) {
        var pendingCodes = definitions
            .subList(firstPending, definitions.size())
            .stream()
            .map(AchievementDefinitionEntity::code)
            .toList();
        return new AchievementRefreshResult(observed, evaluated, pendingCodes, awarded);
    }
}
