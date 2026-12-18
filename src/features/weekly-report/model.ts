export const names = { LIFE: "生活", WORK: "工作", FINANCE: "财务" } as const;
export type Kind = keyof typeof names;
export const phases = {
  QUEUED: "等待生成",
  GENERATING: "正在生成",
  READY: "已生成",
  EMPTY: "这一周没有相关记录",
  MISSING: "数据待补齐，暂不计算缺失数据",
  AI_DISABLED: "AI 未开启，已保留统计",
  AI_LIMIT: "AI 繁忙或额度不足",
  AI_RETRY: "AI 暂不可用，稍后自动重试",
  AI_FAILED: "AI 暂不可用，可重新统计",
  STOPPED: "已停止生成",
};
export type Brief = { week: string; kind: Kind; phase: keyof typeof phases; unread: boolean };
export type Index = {
  enabled: boolean;
  revision: number;
  nextDue: number | null;
  currentWeek: string;
  items: Brief[];
};
export type Metrics = {
  计划数?: number;
  完成数?: number;
  记录数?: number;
  打卡次数?: number;
  跨周完成?: number;
  日记篇数?: number;
  收入分?: number;
  支出分?: number;
  结余分?: number;
  流水笔数?: number;
  每日支出分?: Record<string, number>;
  归属支出分?: Record<string, number>;
  分类支出分?: Record<string, number>;
  事项?: string[];
  下周安排?: string[];
};
export type Stats = {
  week: string;
  current: Metrics;
  previous: Metrics;
  largest: { day: string; category: string; cents: number; remark: string }[];
};
export type Report = Brief & {
  stats: Stats | null;
  cutoff: number | null;
  aiText: string | null;
  generatedAt: number | null;
  draft: string | null;
  reflection: string | null;
  goal: string | null;
  version: number;
};
export type Fields = { draft: string; reflection: string; goal: string };
/** 始终用北京日期显示，避免跨时区改变周次。 */
export function period(week: string) {
  const end = new Date(Date.parse(week + "T00:00:00Z") + 6 * 86400000).toISOString().slice(0, 10);
  return (
    week.replaceAll("-", ".") +
    " — " +
    end.slice(week.slice(0, 4) === end.slice(0, 4) ? 5 : 0).replaceAll("-", ".")
  );
}
/** 以分求差，最后统一转元。 */
export function money(n: number) {
  return "¥" + (n / 100).toFixed(2);
}
/** 计划基数为空时不展示虚假的零完成率。 */
export function rate(m: Metrics) {
  return m.计划数 ? Math.round((100 * (m.完成数 ?? 0)) / m.计划数) : null;
}
/** 大额排除只影响当前分析，不改变报告统计和导出。 */
export function adjusted(s: Stats, hidden: number[]) {
  const daily = { ...s.current.每日支出分 },
    categories = { ...s.current.分类支出分 };
  let cost = s.current.支出分 ?? 0;
  s.largest.forEach((v, i) => {
    if (hidden.includes(i)) {
      cost -= v.cents;
      daily[v.day] -= v.cents;
      categories[v.category] -= v.cents;
    }
  });
  return { cost, daily, categories };
}
/** 只复制当前模板可见内容，财务明细与私人备注不随工作周报导出。 */
export function reportText(row: Report, form: Fields, withStats: boolean) {
  const lines = [names[row.kind] + "周报 · " + period(row.week), form.draft];
  const m = row.stats?.current;
  if (withStats && m) {
    const metrics =
      row.kind === "WORK"
        ? (["计划数", "完成数", "跨周完成", "记录数"] as const)
        : row.kind === "LIFE"
          ? ([
              "计划数",
              "完成数",
              "记录数",
              "打卡次数",
              "日记篇数",
              "收入分",
              "支出分",
              "结余分",
            ] as const)
          : (["收入分", "支出分", "结余分", "流水笔数"] as const);
    const values = metrics.map((k) =>
      k.endsWith("分") ? k.slice(0, -1) + " " + money(m[k] ?? 0) : k + " " + (m[k] ?? 0),
    );
    lines.push(values.join("  "));
    if (row.kind !== "FINANCE") lines.push(...(m.事项 ?? []), ...(m.下周安排 ?? []));
    if (row.kind === "FINANCE")
      for (const group of [m.归属支出分, m.分类支出分])
        lines.push(
          Object.entries(group ?? {})
            .map(([k, n]) => k + " " + money(n))
            .join("  "),
        );
  }
  if (form.reflection) lines.push("本周复盘\n" + form.reflection);
  if (form.goal) lines.push("下周目标\n" + form.goal);
  return lines.filter(Boolean).join("\n\n");
}
/** 账户切换由调用方终止网络请求。 */
export async function request<T>(
  cfg: { server: string; token: string },
  path: string,
  signal: AbortSignal,
  method = "GET",
  body?: unknown,
): Promise<T> {
  const response = await fetch(cfg.server + "/api/weekly/" + path, {
    cache: "no-store",
    method,
    signal: AbortSignal.any([signal, AbortSignal.timeout(15000)]),
    headers: { authorization: "Bearer " + cfg.token, "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const value = await response.json().catch(() => null);
  if (!response.ok || value === null)
    throw new Error(
      response.status === 401
        ? "登录已过期，请重新登录"
        : (value?.error ?? "周报服务暂时不可用，请稍后重试"),
    );
  return value as T;
}
