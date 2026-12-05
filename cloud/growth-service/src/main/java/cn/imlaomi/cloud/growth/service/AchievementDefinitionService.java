package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.AchievementDefinitionDao;
import cn.imlaomi.cloud.growth.entity.AchievementDefinitionEntity;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 管理可配置成就的读取和默认定义，不判断用户达标或发放奖励。 */
@Service
public class AchievementDefinitionService {

    private final AchievementDefinitionDao dao;

    /** 注入 Spring 管理的 MyBatis DAO 代理。 */
    public AchievementDefinitionService(AchievementDefinitionDao dao) {
        this.dao = dao;
    }

    /** 在一个事务中补齐三条默认定义，重复启动不覆盖数据库中的任何已有配置。 */
    @Transactional
    public void initializeDefaults() {
        long now = System.currentTimeMillis();
        List<AchievementDefinitionEntity> defaults = List.of(
            new AchievementDefinitionEntity(
                "first_plan",
                "初次行动",
                "完成第一个自己创建的计划",
                AchievementMetric.PLAN_COMPLETED_COUNT,
                1,
                AchievementLevel.SMALL,
                true,
                1,
                now,
                now
            ),
            new AchievementDefinitionEntity(
                "ten_plans",
                "行动达人",
                "累计完成十个自己创建的计划",
                AchievementMetric.PLAN_COMPLETED_COUNT,
                10,
                AchievementLevel.LARGE,
                true,
                1,
                now,
                now
            ),
            new AchievementDefinitionEntity(
                "first_diary",
                "初次落笔",
                "保存第一篇有效云端日记",
                AchievementMetric.DIARY_ENTRY_COUNT,
                1,
                AchievementLevel.SMALL,
                true,
                1,
                now,
                now
            )
        );
        for (AchievementDefinitionEntity definition : defaults)
            dao.insertMissing(validate(definition));
    }

    /** 每次重新查询并校验当前启用配置，同类规则新增门槛无需更改 Java 分支。 */
    @Transactional(readOnly = true)
    public List<AchievementDefinitionEntity> listEnabled() {
        return dao.listEnabled().stream().map(this::validate).toList();
    }

    /** 在已锁钱包的可写事务中复核当前配置，禁止沿用过期、停用或缺失的定义发奖。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AchievementDefinitionEntity lockForAward(String code, long expectedVersion) {
        if (
            !TransactionSynchronizationManager.isActualTransactionActive() ||
            TransactionSynchronizationManager.isCurrentTransactionReadOnly()
        ) throw new IllegalTransactionStateException("成就配置复核需要已有的可写事务");
        if (
            code == null || !code.matches("[A-Za-z0-9_-]{1,48}") || expectedVersion < 1
        ) throw new ApiException(400, "成就编码或配置版本无效");

        // 锁定读必须使用当前数据库状态，不能复用远程统计前读取的旧配置。
        var current = dao.findForUpdate(code);
        if (
            current == null || !current.enabled() || current.version() != expectedVersion
        ) throw new ApiException(409, "成就配置已变化，请重新核对进度");
        return validate(current);
    }

    /** 拒绝无效的数据库配置；枚举之外的规则或等级同时由 MyBatis 映射拒绝。 */
    private AchievementDefinitionEntity validate(AchievementDefinitionEntity definition) {
        if (
            definition == null ||
            definition.code() == null ||
            !definition.code().matches("[A-Za-z0-9_-]{1,48}") ||
            definition.name() == null ||
            definition.name().isBlank() ||
            definition.name().length() > 40 ||
            definition.description() == null ||
            definition.description().length() > 200 ||
            definition.metricType() == null ||
            definition.targetValue() < 1 ||
            definition.targetValue() > 1000000000L ||
            definition.level() == null ||
            definition.version() < 1
        ) throw new IllegalStateException("成就配置无效");
        return definition;
    }
}
