import type { GrowthConfig, PendingOperation, ResultStatus } from "./types";

export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const CODE = /^[a-z][a-z0-9_-]{0,47}$/;

/** 白白币与版本全程使用规范十进制字符串，不丢失 long 精度。 */
export function unsigned(value: unknown, positive = false): value is string {
  return (
    typeof value === "string" &&
    (positive ? /^[1-9]\d{0,18}$/ : /^(0|[1-9]\d{0,18})$/).test(value) &&
    BigInt(value) <= 9223372036854775807n
  );
}

/** 固定资源映射，未知资源键不转成任意图片地址或 HTML。 */
export function badgeIcon(key: string) {
  return (
    ({ "cat-paw": "🐾", "little-star": "⭐", "four-leaf-clover": "🍀" } as Record<string, string>)[
      key
    ] ?? "🏅"
  );
}

/** 时间明确按北京时间展示，下一次发行时间由服务器提供。 */
export function beijingTime(value: number) {
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "numeric",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).format(value);
}

/** 仅确定的业务终态允许结束本次资金操作，UNKNOWN 必须继续保留。 */
export function terminal(status: ResultStatus) {
  return status !== "UNKNOWN";
}

/** 状态与 HTTP 故障分别展示，不把请求失败当作无库存。 */
export function resultMessage(status: ResultStatus) {
  return {
    UNKNOWN: "结果还未确认，请保留原请求编号继续核对。",
    SUCCEEDED: "已确认成功，云端记录已保存。",
    SOLD_OUT: "这次没有抢到，库存已被领完。",
    INSUFFICIENT_BALANCE: "这次购买时白白币不足，没有扣款。",
    UNAVAILABLE: "这件徽章已下架，没有扣款。",
    PRODUCT_CHANGED: "商品配置已变化，没有扣款，请重新确认。",
  }[status];
}

/** 服务器及账号隔离，不在存储键里保存登录令牌；旧的无账号会话需先重新登录。 */
export function pendingKey(cfg: GrowthConfig) {
  if (!cfg.username) throw new Error("请重新登录，确认当前账号后再领取或购买。");
  return "miji.growth.pending.v1:" + JSON.stringify([cfg.server.replace(/\/+$/, ""), cfg.username]);
}

/** 验证待确认身份，只恢复请求，不信任本地余额、售价或所有权。 */
export function parsePending(raw: string | null): PendingOperation | null {
  if (raw === null) return null;
  const value = JSON.parse(raw) as Partial<PendingOperation> & {
    badgeCode?: unknown;
    expectedDefinitionVersion?: unknown;
  };
  if (
    !value ||
    !UUID.test(value.requestId ?? "") ||
    !Number.isSafeInteger(value.createdAt) ||
    value.createdAt! <= 0 ||
    !(
      value.kind === "claim" ||
      (value.kind === "purchase" &&
        typeof value.badgeCode === "string" &&
        CODE.test(value.badgeCode) &&
        unsigned(value.expectedDefinitionVersion, true))
    )
  )
    throw new Error("待确认记录无法读取，请保留原请求记录并联系维护者核对，暂不发起新操作。");
  return value as PendingOperation;
}

export interface PendingStorage {
  /** 读取当前账号的待确认请求。 */
  getItem(key: string): string | null;
  /** 在发送请求前保存稳定身份。 */
  setItem(key: string, value: string): void;
  /** 只清理已经确认的原请求。 */
  removeItem(key: string): void;
}

/** 必须先保存并回读稳定身份；存储失败时禁止发出资金写请求。 */
export function savePending(storage: PendingStorage, key: string, value: PendingOperation) {
  const previous = parsePending(storage.getItem(key));
  if (previous && previous.requestId !== value.requestId)
    throw new Error("已有待确认操作，请先核对原请求。");
  const raw = JSON.stringify(value);
  storage.setItem(key, raw);
  if (storage.getItem(key) !== raw) throw new Error("无法保存请求编号，本次操作未发出。");
}

/** 只清理已经确认的原编号，迟到响应不能删除另一个新请求。 */
export function clearPending(storage: PendingStorage, key: string, requestId: string) {
  if (parsePending(storage.getItem(key))?.requestId === requestId) storage.removeItem(key);
}

/** 用响应到达后的剩余时间保证遮罩至少一秒，不提前释放进行中的请求。 */
export function maskRemaining(started: number, now: number) {
  return Math.max(0, 1000 - (now - started));
}
