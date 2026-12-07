package cn.imlaomi.cloud.growth.entity;

/** 徽章商品定义与唯一库存，配置版本和库存版本分别管理。 */
public record BadgeDefinitionEntity(
    /** 稳定商品编码，全服唯一，不复用已售编码。 */
    String code,
    /** 当前商品名称。 */
    String name,
    /** 当前商品介绍。 */
    String description,
    /** 前端固定资源键，不保存任意脚本或网址。 */
    String iconKey,
    /** 服务端确定的正整数白白币价格。 */
    long price,
    /** 是否上架，售罄商品仍可保持上架展示。 */
    boolean enabled,
    /** 商品配置版本，修改价格或上下架时递增。 */
    long version,
    /** 全服剩余库存，只能为一或零。 */
    long remainingStock,
    /** 库存版本，初始零，唯一一枚售出后为一。 */
    long stockVersion,
    /** 商品创建时间，Unix 毫秒。 */
    long createdAt,
    /** 最近配置或库存变更时间，Unix 毫秒。 */
    long updatedAt
) {}
