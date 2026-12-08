import { CODE, UUID, unsigned } from "./model";
import type {
  GrowthConfig,
  Overview,
  Pool,
  Product,
  Page,
  Mine,
  Display,
  ClaimReceipt,
  PurchaseReceipt,
  PendingOperation,
  Achievements,
  RefreshResult,
  Transactions,
} from "./types";

/** HTTP 和网络失败保留状态，不能被 UI 误解为库存业务终态。 */
export class GrowthError extends Error {
  /** retryAfter 仅表示限流等待，不代表购买已执行。 */
  constructor(
    message: string,
    readonly status: number,
    readonly retryAfter = 0,
  ) {
    super(message);
    this.name = "GrowthError";
  }
}

/** 非法响应保持结果未确认，不能解除待确认身份。 */
function invalid(): never {
  throw new GrowthError("服务器响应未通过校验，结果未确认；请用原请求编号核对。", 502);
}
/** 把未知 JSON 限定为普通对象，不在协议边界使用 any。 */
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) return invalid();
  return value as Record<string, unknown>;
}
/** 有界非空文本用于显示，不作为 HTML 解释。 */
function text(value: unknown, max = 200): value is string {
  return typeof value === "string" && value.length > 0 && value.length <= max;
}
/** 时间戳必须是可安全展示的正整数。 */
function time(value: unknown): value is number {
  return Number.isSafeInteger(value) && (value as number) > 0;
}
/** UUID 不接受数字、短写法或大写改写。 */
function uuid(value: unknown): value is string {
  return typeof value === "string" && UUID.test(value);
}
/** 固定编码不接受 URL 或脚本。 */
function code(value: unknown): value is string {
  return typeof value === "string" && CODE.test(value);
}
/** HTTP 响应、超时与外部取消分开处理，所有读取禁止缓存。 */
async function call(
  cfg: GrowthConfig,
  path: string,
  method = "GET",
  body?: unknown,
  signal?: AbortSignal,
): Promise<Record<string, unknown>> {
  let response: Response;
  try {
    response = await fetch(cfg.server + "/api/growth" + path, {
      method,
      cache: "no-store",
      headers: { authorization: "Bearer " + cfg.token, "content-type": "application/json" },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
      signal: signal
        ? AbortSignal.any([signal, AbortSignal.timeout(15000)])
        : AbortSignal.timeout(15000),
    });
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new GrowthError("无法连接成长服务或请求超时。写入结果未确认，请用原请求编号核对。", 0);
  }
  const value: unknown = await response.json().catch(() => null);
  if (!response.ok) {
    const error = value && typeof value === "object" && "error" in value ? value.error : null;
    const fallback =
      response.status === 401
        ? "登录已过期，请重新登录后核对原请求。"
        : response.status === 404
          ? "当前服务器尚未提供这个成长功能。"
          : response.status === 409
            ? "记录已变化，请刷新后重新确认。"
            : "成长服务暂不可用，请保留原请求编号。";
    throw new GrowthError(
      text(error) ? error : fallback,
      response.status,
      Math.min(60, Math.max(0, Number(response.headers.get("Retry-After")) || 0)),
    );
  }
  return object(value);
}
/** 检查全部必需能力，旧服务返回 HTML 或缺少商城时不发资金写入。 */
export async function capabilities(cfg: GrowthConfig, signal?: AbortSignal) {
  const row = await call(cfg, "/capabilities", "GET", undefined, signal);
  if (
    row.protocol !== "growth-v1" ||
    row.currency !== "BAIBAI_COIN" ||
    !Array.isArray(row.features) ||
    !["wallet-overview", "coin-claims", "achievements", "badge-purchases", "badge-display"].every(
      (x) => (row.features as unknown[]).includes(x),
    )
  )
    throw new GrowthError("当前服务器尚未提供完整成长功能。", 404);
}
/** 只读当前余额，不用领取回执的历史余额代替当前余额。 */
export async function overview(cfg: GrowthConfig, signal?: AbortSignal): Promise<Overview> {
  const row = await call(cfg, "/overview", "GET", undefined, signal);
  if (
    !unsigned(row.balance) ||
    !unsigned(row.walletVersion) ||
    typeof row.walletInitialized !== "boolean" ||
    !unsigned(row.unlockedAchievementCount) ||
    !(row.walletUpdatedAt === null || time(row.walletUpdatedAt))
  )
    invalid();
  return row as unknown as Overview;
}
/** 池的库存和下一次北京时间由服务器决定，前端不自行增加库存。 */
export async function pool(cfg: GrowthConfig, signal?: AbortSignal): Promise<Pool> {
  const row = await call(cfg, "/coin-pool", "GET", undefined, signal);
  if (
    ![row.available, row.totalIssued, row.totalClaimed].every((x) => unsigned(x)) ||
    !time(row.nextReleaseAt) ||
    !time(row.observedAt) ||
    typeof row.issuanceCaughtUp !== "boolean" ||
    !(
      row.issuedThrough === null ||
      (typeof row.issuedThrough === "string" && /^\d{4}-\d{2}-\d{2}$/.test(row.issuedThrough))
    )
  )
    invalid();
  if (
    BigInt(row.totalIssued as string) - BigInt(row.totalClaimed as string) !==
    BigInt(row.available as string)
  )
    invalid();
  return row as unknown as Pool;
}
/** 读取可见商品并校验固定唯一库存，金额和版本不转浮点数。 */
export async function catalog(
  cfg: GrowthConfig,
  after?: string,
  signal?: AbortSignal,
): Promise<Page<Product>> {
  const row = await call(
    cfg,
    "/shop/badges?" +
      new URLSearchParams({ pageSize: "20", ...(after ? { afterCode: after } : {}) }),
    "GET",
    undefined,
    signal,
  );
  page(row);
  for (const value of row.items as unknown[]) {
    const item = object(value);
    if (
      !code(item.code) ||
      !text(item.name, 40) ||
      typeof item.description !== "string" ||
      item.description.length > 200 ||
      !code(item.iconKey) ||
      !unsigned(item.price, true) ||
      !unsigned(item.definitionVersion, true) ||
      !["0", "1"].includes(item.remainingStock as string) ||
      item.soldOut !== (item.remainingStock === "0")
    )
      invalid();
  }
  return row as unknown as Page<Product>;
}
/** 有界编码游标，前端不无界拉取全库。 */
function page(row: Record<string, unknown>) {
  if (
    !Array.isArray(row.items) ||
    row.items.length > 20 ||
    typeof row.hasMore !== "boolean" ||
    !(row.nextAfterCode === null || code(row.nextAfterCode)) ||
    row.hasMore !== (row.nextAfterCode !== null)
  )
    invalid();
}
/** 展示必须携带版本；空选择是明确取消。 */
function displayResponse(value: unknown): Display {
  const row = object(value);
  if (!(row.badgeCode === null || code(row.badgeCode)) || !unsigned(row.version)) invalid();
  return row as unknown as Display;
}
/** 本人徽章和选择一并读取，不根据商城售罄推断所有权。 */
export async function mine(cfg: GrowthConfig, after?: string, signal?: AbortSignal): Promise<Mine> {
  const row = await call(
    cfg,
    "/badges/mine?" +
      new URLSearchParams({ pageSize: "20", ...(after ? { afterCode: after } : {}) }),
    "GET",
    undefined,
    signal,
  );
  page(row);
  displayResponse(row.display);
  for (const value of row.items as unknown[]) {
    const item = object(value);
    if (
      !code(item.badgeCode) ||
      !text(item.name, 40) ||
      !code(item.iconKey) ||
      !time(item.acquiredAt)
    )
      invalid();
  }
  return row as unknown as Mine;
}
/** 展示冲突交给调用方刷新，不自动用新版本覆盖旧操作。 */
export async function setDisplay(
  cfg: GrowthConfig,
  badgeCode: string | null,
  expectedVersion: string,
  signal?: AbortSignal,
) {
  return displayResponse(
    await call(cfg, "/badges/display", "PUT", { badgeCode, expectedVersion }, signal),
  );
}
/** 领取的 POST 和查询回执统一校验，错误编号或金额不能被视为确认。 */
function claimResponse(row: Record<string, unknown>, id: string, query: boolean): ClaimReceipt {
  if (
    row.requestId !== id ||
    row.operation !== "COIN_CLAIM" ||
    !["UNKNOWN", "SUCCEEDED", "SOLD_OUT"].includes(row.status as string)
  )
    invalid();
  if (row.status === "UNKNOWN") {
    if (!query || row.result !== null) invalid();
    return {
      requestId: id,
      status: "UNKNOWN",
      amount: null,
      transactionId: null,
      balanceAfter: null,
      walletVersion: null,
      completedAt: null,
    };
  }
  const result = query ? object(row.result) : row;
  if (!time(result.completedAt)) invalid();
  if (
    row.status === "SUCCEEDED"
      ? result.amount !== "1" ||
        !uuid(result.transactionId) ||
        !unsigned(result.balanceAfter, true) ||
        !unsigned(result.walletVersion, true)
      : result.amount !== "0" ||
        result.transactionId !== null ||
        result.balanceAfter !== null ||
        result.walletVersion !== null
  )
    invalid();
  return {
    requestId: id,
    status: row.status as ClaimReceipt["status"],
    amount: result.amount as string,
    transactionId: result.transactionId as string | null,
    balanceAfter: result.balanceAfter as string | null,
    walletVersion: result.walletVersion as string | null,
    completedAt: result.completedAt as number,
  };
}
/** 商城终态须具有完整价格及资金快照，失败不能包含扣款。 */
function purchaseResponse(
  row: Record<string, unknown>,
  op: Extract<PendingOperation, { kind: "purchase" }>,
): PurchaseReceipt {
  if (
    row.requestId !== op.requestId ||
    typeof row.replayed !== "boolean" ||
    ![
      "UNKNOWN",
      "SUCCEEDED",
      "SOLD_OUT",
      "INSUFFICIENT_BALANCE",
      "UNAVAILABLE",
      "PRODUCT_CHANGED",
    ].includes(row.status as string)
  )
    invalid();
  if (row.status === "UNKNOWN") {
    if (row.result !== null) invalid();
    return row as unknown as PurchaseReceipt;
  }
  const value = object(row.result);
  if (
    !uuid(value.orderId) ||
    value.badgeCode !== op.badgeCode ||
    !text(value.name, 40) ||
    !code(value.iconKey) ||
    !unsigned(value.price, true) ||
    !unsigned(value.definitionVersion, true) ||
    !time(value.completedAt)
  )
    invalid();
  if (
    row.status === "SUCCEEDED"
      ? value.chargedCoins !== value.price ||
        value.definitionVersion !== op.expectedDefinitionVersion ||
        !uuid(value.transactionId) ||
        !unsigned(value.balanceAfter) ||
        !unsigned(value.walletVersion, true)
      : value.chargedCoins !== "0" ||
        value.transactionId !== null ||
        value.balanceAfter !== null ||
        value.walletVersion !== null
  )
    invalid();
  return row as unknown as PurchaseReceipt;
}
/** 仅使用已保存的身份提交新操作或显式重试，绝不在网络失败后生成新 ID。 */
export async function submit(cfg: GrowthConfig, op: PendingOperation, signal?: AbortSignal) {
  return op.kind === "claim"
    ? claimResponse(
        await call(cfg, "/coin-claims", "POST", { requestId: op.requestId }, signal),
        op.requestId,
        false,
      )
    : purchaseResponse(
        await call(
          cfg,
          "/shop/purchases",
          "POST",
          {
            requestId: op.requestId,
            badgeCode: op.badgeCode,
            expectedDefinitionVersion: op.expectedDefinitionVersion,
          },
          signal,
        ),
        op,
      );
}
/** 只查询原结果，UNKNOWN 不证明失败也不会自动重新写入。 */
export async function resolve(cfg: GrowthConfig, op: PendingOperation, signal?: AbortSignal) {
  return op.kind === "claim"
    ? claimResponse(
        await call(cfg, "/requests/" + op.requestId, "GET", undefined, signal),
        op.requestId,
        true,
      )
    : purchaseResponse(
        await call(cfg, "/shop/purchases/" + op.requestId, "GET", undefined, signal),
        op,
      );
}
/** 成就统计必须是非负安全整数，正文内容不传到成长前端。 */
export async function achievements(cfg: GrowthConfig, signal?: AbortSignal): Promise<Achievements> {
  const row = await call(cfg, "/achievements", "GET", undefined, signal);
  const progress = object(row.progress);
  if (
    ![progress.completedPlanCount, progress.diaryEntryCount].every(
      (x) => Number.isSafeInteger(x) && (x as number) >= 0,
    ) ||
    !Array.isArray(row.definitions) ||
    !Array.isArray(row.unlocked)
  )
    invalid();
  for (const value of [...row.definitions, ...row.unlocked]) {
    const item = object(value);
    if (
      !code(item.code) ||
      !text(item.name, 40) ||
      !["SMALL", "LARGE"].includes(item.level as string) ||
      ![1, 2].includes(item.rewardCoins as number) ||
      !Number.isSafeInteger(item.targetValue) ||
      (item.targetValue as number) < 1 ||
      !["PLAN_COMPLETED_COUNT", "DIARY_ENTRY_COUNT"].includes(item.metricType as string)
    )
      invalid();
  }
  return row as unknown as Achievements;
}
/** 显式核对成就并发奖，部分完成时不能展示成全部成功。 */
export async function refreshAchievements(
  cfg: GrowthConfig,
  signal?: AbortSignal,
): Promise<RefreshResult> {
  const row = await call(cfg, "/achievements/refresh", "POST", {}, signal);
  if (
    !unsigned(row.awardedCoins) ||
    typeof row.complete !== "boolean" ||
    !Array.isArray(row.pendingCodes) ||
    !row.pendingCodes.every(code) ||
    !Array.isArray(row.evaluated)
  )
    invalid();
  return row as unknown as RefreshResult;
}
/** 钱包历史使用稳定版本游标，负数字符串仅允许商城支出。 */
export async function transactions(
  cfg: GrowthConfig,
  before?: string,
  signal?: AbortSignal,
): Promise<Transactions> {
  const row = await call(
    cfg,
    "/wallet/transactions?" +
      new URLSearchParams({ pageSize: "20", ...(before ? { beforeVersion: before } : {}) }),
    "GET",
    undefined,
    signal,
  );
  if (
    !Array.isArray(row.items) ||
    row.items.length > 20 ||
    typeof row.hasMore !== "boolean" ||
    !(row.nextBeforeVersion === null || unsigned(row.nextBeforeVersion, true)) ||
    row.hasMore !== (row.nextBeforeVersion !== null)
  )
    invalid();
  for (const value of row.items) {
    const item = object(value);
    if (
      !uuid(item.id) ||
      !unsigned(item.balanceAfter) ||
      !unsigned(item.walletVersion, true) ||
      !time(item.createdAt) ||
      !(item.sourceType === "SHOP_PURCHASE"
        ? typeof item.delta === "string" && /^-[1-9]\d{0,6}$/.test(item.delta)
        : ["ACHIEVEMENT", "POOL_CLAIM"].includes(item.sourceType as string) &&
          ["1", "2"].includes(item.delta as string))
    )
      invalid();
  }
  return row as unknown as Transactions;
}
