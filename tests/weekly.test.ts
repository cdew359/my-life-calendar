import test from "node:test";
import assert from "node:assert/strict";
import {
  adjusted,
  rate,
  reportText,
  period,
  request,
  type Report,
  type Stats,
} from "../src/features/weekly-report/model";

const stats: Stats = {
  week: "2025-12-29",
  current: {
    计划数: 0,
    事项: ["工作成果"],
    支出分: 320,
    每日支出分: { "2026-01-01": 320 },
    分类支出分: { 餐饮: 320 },
    归属支出分: { 家庭: 320 },
  },
  previous: {},
  largest: [{ category: "餐饮", remark: "私人备注", day: "2026-01-01", cents: 300 }],
};
const row: Report = {
  week: stats.week,
  stats,
  kind: "WORK",
  cutoff: 10,
  unread: true,
  generatedAt: 10,
  aiText: "未选用的原稿",
  draft: null,
  reflection: null,
  goal: null,
  version: 1,
  phase: "READY",
};
const fields = { draft: "我的总结", reflection: "", goal: "发布" };
test("跨年周、空计划及完成率", () => {
  assert.equal(period(stats.week), "2025.12.29 — 2026.01.04");
  assert.equal(rate(stats.current), null);
  assert.equal(rate({ 计划数: 3, 完成数: 2 }), 67);
});
test("工作周报导出只用当前草稿和选中的工作统计", () => {
  const output = reportText(row, fields, true);
  assert.match(output, /工作成果/);
  assert.match(output, /我的总结/);
  assert.doesNotMatch(output, /私人备注|家庭|餐饮|未选用|支出/);
  assert.doesNotMatch(reportText(row, fields, false), /工作成果/);
});
test("排除大额后按分计算且不改动原报告", () => {
  const changed = adjusted(stats, [0]);
  assert.equal(changed.cost, 20);
  assert.equal(changed.categories.餐饮, 20);
  assert.equal(changed.daily["2026-01-01"], 20);
  assert.equal(stats.current.分类支出分?.餐饮, 320);
  assert.equal(adjusted(stats, []).cost, 320);
});
test("中止旧账号请求，服务不可用时不能当作空周", async (t) => {
  const cfg = { server: "https://weekly.invalid", token: "fixture" };
  const controller = new AbortController();
  t.mock.method(globalThis, "fetch", async (_url: string, opts: RequestInit) => {
    opts.signal?.throwIfAborted();
    return new Response("unavailable", { status: 503 });
  });
  await assert.rejects(request(cfg, "reports", controller.signal), /暂时不可用/);
  controller.abort();
  await assert.rejects(request(cfg, "reports", controller.signal), { name: "AbortError" });
});
