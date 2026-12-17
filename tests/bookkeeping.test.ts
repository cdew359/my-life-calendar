import test from "node:test";
import assert from "node:assert/strict";
import {
  createAttempt,
  formatMoney,
  RequestScope,
  shanghaiToday,
  validAmount,
} from "../src/features/bookkeeping/model";
import * as api from "../src/features/bookkeeping/api";
import type { TransactionInput } from "../src/features/bookkeeping/types";

test("当日支出跨页读取，排除相邻日期和其他类型，读到更早日期即停止", async (t) => {
  const cfg = { server: "https://example.invalid", token: "test" };
  const categoryId = "00000000-0000-4000-8000-000000000002";
  const pages: number[] = [];
  t.mock.method(globalThis, "fetch", async (input: RequestInfo | URL) => {
    const url = new URL(String(input));
    assert.equal(url.searchParams.get("type"), "EXPENSE");
    if (url.pathname.endsWith("/categories"))
      return Response.json([{ id: categoryId, name: "餐饮" }]);
    assert.equal(url.searchParams.get("month"), "2026-12");
    const page = Number(url.searchParams.get("page"));
    pages.push(page);
    const items = (page === 1 ? [18, 17, 17] : [17, 16, 15]).map((day, i) => ({
      id: "00000000-0000-4000-8000-0000000000" + page + i,
      categoryId,
      occurredOn: "2026-12-" + day,
      type: page === 1 && i === 1 ? "INCOME" : "EXPENSE",
      amount: "8.30",
      scope: "FAMILY",
      remark: "早餐",
      version: 1,
      createdAt: 1,
      updatedAt: 1,
      deletedAt: null,
    }));
    return Response.json({ page, pageSize: 3, total: 9, items });
  });
  const rows = await api.dailyDetails(cfg, "2026-12-17", "EXPENSE");
  assert.deepEqual(pages, [1, 2]);
  assert.deepEqual(
    rows.map((row) => row.category),
    ["餐饮", "餐饮"],
  );
  assert.ok(rows.every((row) => row.occurredOn === "2026-12-17" && row.type === "EXPENSE"));
});

test("家庭归属同时传入流水与月度统计，历史待分类记录不丢失", async (t) => {
  const urls: string[] = [];
  const row = {
    id: "00000000-0000-4000-8000-000000000001",
    type: "EXPENSE",
    scope: null,
    amount: "5.00",
    categoryId: "00000000-0000-4000-8000-000000000002",
    occurredOn: "2026-12-06",
    remark: "历史记录",
    version: 1,
    createdAt: 1,
    updatedAt: 1,
    deletedAt: null,
  };
  const cfg = { server: "https://example.invalid", token: "test-token-only" };
  t.mock.method(globalThis, "fetch", async (input: RequestInfo | URL) => {
    urls.push(String(input));
    return Response.json(
      String(input).includes("statistics")
        ? {
            month: "2026-12",
            currency: "CNY",
            income: "0.00",
            expense: "5.00",
            net: "-5.00",
            incomeCount: 0,
            expenseCount: 1,
            expenseByCategory: [],
          }
        : { items: [row], total: 1, page: 1, pageSize: 20 },
    );
  });
  assert.equal(
    (await api.transactions(cfg, { month: "2026-12", page: 1, scope: "UNCLASSIFIED" })).items[0]
      .scope,
    null,
  );
  await api.monthly(cfg, "2026-12", undefined, "FAMILY");
  assert.match(urls[0], /scope=UNCLASSIFIED/);
  assert.match(urls[1], /scope=FAMILY/);
  delete (row as Partial<typeof row>).scope;
  await assert.rejects(api.transactions(cfg, { month: "2026-12", page: 1 }), /有效的记账回执/);
});

test("当日收支只接受相同日期的规范统计，错误不能冒充零值", async (t) => {
  const cfg = { server: "https://example.invalid", token: "test-token-only" };
  const response = {
    date: "2026-11-29",
    currency: "CNY",
    income: "0.00",
    expense: "0.30",
    incomeCount: 0,
    expenseCount: 2,
  };
  t.mock.method(globalThis, "fetch", async () => Response.json(response));
  assert.equal((await api.daily(cfg, "2026-11-29")).expense, "0.30");
  await assert.rejects(api.daily(cfg, "2026-11-30"), /当天收支响应异常/);
  t.mock.restoreAll();
  t.mock.method(globalThis, "fetch", async () =>
    Response.json({ error: "unavailable" }, { status: 503 }),
  );
  await assert.rejects(
    api.daily(cfg, "2026-11-29"),
    (error) => error instanceof api.BookkeepingError && error.status === 503,
  );
});

test("记账金额不接受舍入、指数或非正数，大汇总显示保持精确", () => {
  for (const amount of ["0.01", "0.1", "20.30", "99999999.99"])
    assert.equal(validAmount(amount), true);
  for (const amount of ["0", "0.00", "-1", "1e2", "1.001", "100000000", "NaN", " 1", "01.2"])
    assert.equal(validAmount(amount), false);
  assert.equal(formatMoney("9007199254740993.12"), "9,007,199,254,740,993.12");
  assert.equal(formatMoney("-0.20"), "-0.20");
  assert.equal(formatMoney("oops"), "—");
  assert.equal(shanghaiToday(new Date("2026-11-28T16:01:00Z")), "2026-11-29");
});
test("月份与账号切换会让迟到结果失效，即使服务端未响应取消", async () => {
  const scope = new RequestScope();
  const oldMonth = scope.next();
  const nextMonth = scope.next();
  assert.equal(oldMonth.signal.aborted, true);
  assert.equal(oldMonth.isCurrent(), false);
  assert.equal(nextMonth.isCurrent(), true);
  scope.cancel();
  assert.equal(nextMonth.isCurrent(), false);
  assert.equal(scope.next().isCurrent(), true);
});
test("响应丢失后的新增重试保留请求身份，不能改内容重新提交", () => {
  const input: TransactionInput = {
    type: "EXPENSE",
    scope: "PERSONAL",
    amount: "20.10",
    categoryId: "category",
    occurredOn: "2026-11-29",
    remark: " 午饭 ",
  };
  const attempt = createAttempt(input, null);
  assert.equal(createAttempt(input, attempt).clientRequestId, attempt.clientRequestId);
  assert.equal(attempt.remark, "午饭");
  assert.throws(
    () => createAttempt({ ...input, amount: "21.10" }, attempt),
    /上次新增结果尚未确认/,
  );
  assert.throws(
    () => createAttempt({ ...input, scope: "FAMILY" }, attempt),
    /上次新增结果尚未确认/,
  );
});
test("专属能力可区分未登录、未部署、依赖故障和网络失败", async (t) => {
  const cfg = { server: "https://example.invalid", token: "test-token-only" };
  for (const status of [401, 404, 503]) {
    t.mock.method(
      globalThis,
      "fetch",
      async () => new Response(JSON.stringify({ error: "test" }), { status }),
    );
    await assert.rejects(
      api.capabilities(cfg),
      (error) => error instanceof api.BookkeepingError && error.status === status,
    );
    t.mock.restoreAll();
  }
  t.mock.method(globalThis, "fetch", async () => {
    throw new TypeError("offline");
  });
  await assert.rejects(
    api.capabilities(cfg),
    (error) => error instanceof api.BookkeepingError && error.status === 0,
  );
  t.mock.restoreAll();
  t.mock.method(
    globalThis,
    "fetch",
    async () => new Response("<html>legacy</html>", { status: 200 }),
  );
  await assert.rejects(
    api.capabilities(cfg),
    (error) => error instanceof api.BookkeepingError && error.status === 502,
  );
});
test("列表筛选和统计分开请求，金额仍以字符串写入", async (t) => {
  const urls: string[] = [];
  const bodies: string[] = [];
  t.mock.method(globalThis, "fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
    urls.push(String(input));
    if (init?.body) bodies.push(String(init.body));
    if (String(input).includes("statistics"))
      return Response.json({
        month: "2026-11",
        currency: "CNY",
        income: "100.00",
        expense: "20.30",
        net: "79.70",
        incomeCount: 1,
        expenseCount: 2,
        expenseByCategory: [],
      });
    return Response.json(
      init?.method === "POST"
        ? {
            id: "00000000-0000-4000-8000-000000000001",
            type: "EXPENSE",
            scope: "PERSONAL",
            amount: "0.20",
            categoryId: "00000000-0000-4000-8000-000000000002",
            occurredOn: "2026-11-29",
            remark: "",
            version: 1,
            createdAt: 1,
            updatedAt: 1,
            deletedAt: null,
          }
        : { items: [], total: 21, page: 2, pageSize: 20 },
    );
  });
  const cfg = { server: "https://example.invalid", token: "test-token-only" };
  await api.transactions(cfg, { month: "2026-11", type: "EXPENSE", categoryId: "food", page: 2 });
  await api.monthly(cfg, "2026-11");
  await api.create(cfg, {
    clientRequestId: "request",
    type: "EXPENSE",
    scope: "PERSONAL",
    amount: "0.20",
    categoryId: "food",
    occurredOn: "2026-11-29",
    remark: "",
  });
  assert.match(urls[0], /type=EXPENSE/);
  assert.match(urls[0], /page=2/);
  assert.equal(urls[1], "https://example.invalid/api/bookkeeping/statistics/monthly?month=2026-11");
  assert.equal(JSON.parse(bodies[0]).amount, "0.20");
});

test("HTTP成功但缺失有效记账回执时，不能声称已保存", async (t) => {
  t.mock.method(globalThis, "fetch", async () => Response.json({ ok: true }));
  const cfg = { server: "https://example.invalid", token: "test-token-only" };
  await assert.rejects(
    api.create(cfg, {
      clientRequestId: "request",
      type: "EXPENSE",
      scope: "PERSONAL",
      amount: "0.20",
      categoryId: "category",
      occurredOn: "2026-11-29",
      remark: "",
    }),
    (error) => error instanceof api.BookkeepingError && error.status === 502,
  );
});
