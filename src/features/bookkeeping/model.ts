import type { CreateInput, TransactionInput } from "./types";

/** 北京时间的今天，独立于客户端所在时区。 */
export function shanghaiToday(now = new Date()): string {
  const parts = new Intl.DateTimeFormat("en", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(now);
  return ["year", "month", "day"].map((key) => parts.find((p) => p.type === key)!.value).join("-");
}
/** 校验十进制正金额，不舍入、不接受科学计数法。 */
export function validAmount(value: string): boolean {
  return /^(?:0|[1-9]\d{0,7})(?:\.\d{1,2})?$/.test(value) && /[1-9]/.test(value);
}
/** 使用 BigInt 排版，汇总金额也不会经过浮点数。 */
export function formatMoney(value: string): string {
  if (!/^-?\d+\.\d{2}$/.test(value)) return "—";
  const negative = value.startsWith("-");
  const [whole, fraction] = value.replace(/^-/, "").split(".");
  return (
    (negative ? "-" : "") + new Intl.NumberFormat("zh-CN").format(BigInt(whole)) + "." + fraction
  );
}
/** 仅当前请求可以回写界面；取消会同时使已有请求身份失效。 */
export class RequestScope {
  private controller: AbortController | null = null;
  private revision = 0;
  /** 取消旧查询并为下一次读取建立独立身份。 */
  next() {
    this.cancel();
    const revision = this.revision;
    const controller = (this.controller = new AbortController());
    return {
      signal: controller.signal,
      /** 验证响应仍属于当前账号与筛选上下文。 */
      isCurrent: () => revision === this.revision && !controller.signal.aborted,
    };
  }
  /** 账号切换、月份切换和卸载时使所有旧结果失效。 */
  cancel() {
    this.revision++;
    this.controller?.abort();
    this.controller = null;
  }
}
/** 同一未确认新增的重试保留身份，编辑输入后不允许含糊地重用。 */
export function createAttempt(input: TransactionInput, previous: CreateInput | null): CreateInput {
  const normalized = { ...input, amount: input.amount, remark: input.remark.trim() };
  if (previous) {
    const { clientRequestId, ...old } = previous;
    if (JSON.stringify(old) !== JSON.stringify(normalized))
      throw new Error("上次新增结果尚未确认，请先按原内容重试或刷新流水核对，再记下一笔。");
    return { ...normalized, clientRequestId };
  }
  return { ...normalized, clientRequestId: crypto.randomUUID() };
}

/** 家庭和个人标签仅表示收支归属，不改变账号数据权限。 */
export function scopeLabel(scope: string | null): string {
  return scope === "FAMILY" ? "家庭开销" : scope === "PERSONAL" ? "个人开销" : "待分类";
}
