import type {
  BookkeepingConfig,
  Category,
  TransactionType,
  CreateInput,
  Ledger,
  ListFilter,
  MonthlyStatistics,
  DailyStatistics,
  Transaction,
  TransactionPage,
  UpdateInput,
  ScopeFilter,
} from "./types";
import { validAmount } from "./model";

/** 只有完整、有效的业务回执才能被页面视为保存成功。 */
function transactionResponse(value: unknown): Transaction {
  const row = value as Partial<Transaction> | null;
  const idPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  if (
    !row ||
    typeof row !== "object" ||
    typeof row.id !== "string" ||
    !idPattern.test(row.id) ||
    !["INCOME", "EXPENSE"].includes(row.type ?? "") ||
    !(row.scope === null || row.scope === "FAMILY" || row.scope === "PERSONAL") ||
    typeof row.amount !== "string" ||
    !/^\d+\.\d{2}$/.test(row.amount) ||
    !validAmount(row.amount) ||
    typeof row.categoryId !== "string" ||
    !idPattern.test(row.categoryId) ||
    typeof row.occurredOn !== "string" ||
    !/^\d{4}-\d{2}-\d{2}$/.test(row.occurredOn) ||
    typeof row.remark !== "string" ||
    !Number.isSafeInteger(row.version) ||
    row.version! < 1 ||
    !Number.isSafeInteger(row.createdAt) ||
    !Number.isSafeInteger(row.updatedAt) ||
    !(row.deletedAt === null || Number.isSafeInteger(row.deletedAt))
  ) {
    throw new BookkeepingError(
      "服务器没有返回有效的记账回执，保存结果未确认；请保留表单并刷新核对。",
      502,
    );
  }
  return row as Transaction;
}

/** 保留失败类别，界面可以区分登录、未部署、服务故障及断网。 */
export class BookkeepingError extends Error {
  /** 保存可判定的 HTTP 状态，网络故障使用 0。 */
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message);
    this.name = "BookkeepingError";
  }
}
/** 所有记账请求直接走专属 API，并保留独立超时与上下文取消。 */
async function call<T>(
  config: BookkeepingConfig,
  path: string,
  method = "GET",
  body?: CreateInput | UpdateInput | { expectedVersion: number },
  signal?: AbortSignal,
): Promise<T> {
  let response: Response;
  try {
    response = await fetch(config.server + "/api/bookkeeping" + path, {
      method,
      headers: { authorization: "Bearer " + config.token, "content-type": "application/json" },
      ...(body ? { body: JSON.stringify(body) } : {}),
      signal: signal
        ? AbortSignal.any([signal, AbortSignal.timeout(10000)])
        : AbortSignal.timeout(10000),
    });
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new BookkeepingError(
      "无法连接记账服务或请求超时；本次保存结果未确认，请保留表单并核对后重试。",
      0,
    );
  }
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const fallback =
      response.status === 401
        ? "未登录或登录已过期，请重新登录。"
        : response.status === 404
          ? "当前服务器尚未部署记账功能。"
          : response.status === 409
            ? "记录已在其他设备变更，请刷新核对；编辑内容已保留。"
            : "记账服务暂时不可用，请保留表单后重试。";
    throw new BookkeepingError(
      response.status === 409 ? fallback : typeof data?.error === "string" ? data.error : fallback,
      response.status,
    );
  }
  if (!data || typeof data !== "object")
    throw new BookkeepingError("服务器响应不符合记账协议，请检查服务器是否已更新。", 502);
  return data as T;
}
/** 先确认专属能力，避免把 Node 兼容入口的 HTML 当成记账响应。 */
export async function capabilities(config: BookkeepingConfig, signal?: AbortSignal): Promise<void> {
  const data = await call<{ capability: string; currency: string; transactionScopes?: string[] }>(
    config,
    "/capabilities",
    "GET",
    undefined,
    signal,
  );
  if (
    data.capability !== "bookkeeping-v1" ||
    data.currency !== "CNY" ||
    !data.transactionScopes?.includes("FAMILY") ||
    !data.transactionScopes?.includes("PERSONAL")
  )
    throw new BookkeepingError("当前服务器尚未部署兼容的记账功能。", 404);
}
/** 显式幂等初始化个人账本和预置分类。 */
export async function initialize(config: BookkeepingConfig, signal?: AbortSignal): Promise<Ledger> {
  const data = await call<Ledger>(config, "/ledger", "PUT", undefined, signal);
  if (!data.ledger?.id || data.ledger.currency !== "CNY" || !Array.isArray(data.categories))
    throw new BookkeepingError("账本响应异常，请重试。", 502);
  return data;
}
/** 按月份和筛选读取稳定分页，不把筛选传给整月统计。 */
export async function transactions(
  config: BookkeepingConfig,
  filter: ListFilter,
  signal?: AbortSignal,
): Promise<TransactionPage> {
  const query = new URLSearchParams({
    month: filter.month,
    page: String(filter.page),
    pageSize: String(filter.pageSize ?? 20),
  });
  if (filter.scope) query.set("scope", filter.scope);
  if (filter.type) query.set("type", filter.type);
  if (filter.categoryId) query.set("categoryId", filter.categoryId);
  const data = await call<TransactionPage>(
    config,
    "/transactions?" + query,
    "GET",
    undefined,
    signal,
  );
  if (!Array.isArray(data.items) || !Number.isSafeInteger(data.total) || data.total < 0)
    throw new BookkeepingError("流水响应异常，请重试。", 502);
  data.items = data.items.map(transactionResponse);
  return data;
}
/** 月流水按日期降序排列，同一天可能跨多页。 */
export async function dailyDetails(
  config: BookkeepingConfig,
  date: string,
  type: TransactionType,
  signal?: AbortSignal,
) {
  const rows: Transaction[] = [];
  for (let page = 1; ; page++) {
    const result = await transactions(
      config,
      { month: date.slice(0, 7), type, page, pageSize: 100 },
      signal,
    );
    if (result.page !== page || !Number.isSafeInteger(result.pageSize) || result.pageSize < 1)
      throw new BookkeepingError("流水分页异常，请重试。", 502);
    for (const row of result.items) {
      if (row.occurredOn === date && row.type === type && row.deletedAt === null) rows.push(row);
    }
    if (
      !result.items.length ||
      result.items.some((row) => row.occurredOn < date) ||
      page * result.pageSize >= result.total
    )
      break;
  }
  const categories = rows.length
    ? await call<Category[]>(config, "/categories?type=" + type, "GET", undefined, signal)
    : [];
  const names = new Map(categories.map((c) => [c.id, c.name]));
  return rows.map((row) => ({ ...row, category: names.get(row.categoryId) ?? "未找到分类" }));
}

/** 查询全月概览及分类汇总，不依赖当前流水页。 */
export async function monthly(
  config: BookkeepingConfig,
  month: string,
  signal?: AbortSignal,
  scope?: ScopeFilter,
): Promise<MonthlyStatistics> {
  const query = new URLSearchParams({ month });
  if (scope) query.set("scope", scope);
  const data = await call<MonthlyStatistics>(
    config,
    "/statistics/monthly?" + query,
    "GET",
    undefined,
    signal,
  );
  if (
    data.month !== month ||
    data.currency !== "CNY" ||
    ![data.income, data.expense, data.net].every(
      (x) => typeof x === "string" && /^-?\d+\.\d{2}$/.test(x),
    ) ||
    !Array.isArray(data.expenseByCategory)
  )
    throw new BookkeepingError("统计响应异常，未更新显示内容。", 502);
  return data;
}
/** 按所选业务日期读取当天收支，不用分页数据推算总额。 */
export async function daily(
  config: BookkeepingConfig,
  date: string,
  signal?: AbortSignal,
): Promise<DailyStatistics> {
  const data = await call<DailyStatistics>(
    config,
    "/statistics/daily?" + new URLSearchParams({ date }),
    "GET",
    undefined,
    signal,
  );
  if (
    data.date !== date ||
    data.currency !== "CNY" ||
    ![data.income, data.expense].every(
      (value) => typeof value === "string" && /^\d+\.\d{2}$/.test(value),
    ) ||
    ![data.incomeCount, data.expenseCount].every(
      (value) => Number.isSafeInteger(value) && value >= 0,
    )
  )
    throw new BookkeepingError("当天收支响应异常，请刷新重试。", 502);
  return data;
}
/** 写入已被服务端确认后，通知本页面刷新当日收支。 */
export function notifyBookkeepingChanged() {
  if (typeof window !== "undefined") window.dispatchEvent(new Event("bookkeeping:changed"));
}
/** 使用同一请求身份重试新增；金额以字符串发送。 */
export async function create(
  config: BookkeepingConfig,
  body: CreateInput,
  signal?: AbortSignal,
): Promise<Transaction> {
  const result = transactionResponse(await call(config, "/transactions", "POST", body, signal));
  notifyBookkeepingChanged();
  return result;
}
/** 编辑必须携带当前读取到的版本。 */
export async function update(
  config: BookkeepingConfig,
  id: string,
  body: UpdateInput,
  signal?: AbortSignal,
): Promise<Transaction> {
  const result = transactionResponse(
    await call(config, "/transactions/" + encodeURIComponent(id), "PUT", body, signal),
  );
  notifyBookkeepingChanged();
  return result;
}
/** 删除前由页面确认，后端逻辑删除并保留幂等记录。 */
export async function remove(
  config: BookkeepingConfig,
  id: string,
  expectedVersion: number,
  signal?: AbortSignal,
): Promise<Transaction> {
  const result = transactionResponse(
    await call(
      config,
      "/transactions/" + encodeURIComponent(id),
      "DELETE",
      { expectedVersion },
      signal,
    ),
  );
  if (result.id !== id || result.deletedAt === null)
    throw new BookkeepingError("服务器没有确认删除，请刷新核对。", 502);
  notifyBookkeepingChanged();
  return result;
}
