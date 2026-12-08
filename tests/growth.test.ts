import test from "node:test";
import assert from "node:assert/strict";
import * as api from "../src/features/growth/api";
import {
  clearPending,
  maskRemaining,
  parsePending,
  pendingKey,
  savePending,
  terminal,
  unsigned,
  type PendingStorage,
} from "../src/features/growth/model";
import type { PendingOperation } from "../src/features/growth/types";

const cfg = { server: "https://fixture.invalid", token: "test-token", username: "alice" };
const id = "00000000-0000-4000-8000-000000000001",
  tx = "00000000-0000-4000-8000-000000000002";
const claim: PendingOperation = { kind: "claim", requestId: id, createdAt: 1 };
const purchase: PendingOperation = {
  kind: "purchase",
  requestId: id,
  createdAt: 1,
  badgeCode: "cat_paw",
  expectedDefinitionVersion: "1",
};

/** 独立内存存储用于验证编号保留，不读取用户浏览器数据。 */
function storage(): PendingStorage {
  const rows = new Map<string, string>();
  return {
    /** 读取合成存储值。 */
    getItem: (key) => rows.get(key) ?? null,
    /** 保存合成存储值。 */
    setItem: (key, value) => {
      rows.set(key, value);
    },
    /** 删除合成存储值。 */
    removeItem: (key) => {
      rows.delete(key);
    },
  };
}

/** 每项恢复网络实现，不让合成响应影响其他测试。 */
async function network(value: unknown, work: () => Promise<void>, status = 200) {
  const original = globalThis.fetch;
  globalThis.fetch = async () =>
    new Response(JSON.stringify(value), {
      status,
      headers: { "Content-Type": "application/json" },
    });
  try {
    await work();
  } finally {
    globalThis.fetch = original;
  }
}

test("白白币和版本保留 long 精度，拒绝浮点、指数、前导零和溢出", () => {
  assert.equal(unsigned("9223372036854775807"), true);
  assert.equal(unsigned("0"), true);
  assert.equal(unsigned("0", true), false);
  for (const value of [1, "01", "1.0", "1e3", "-1", "9223372036854775808", null])
    assert.equal(unsigned(value), false);
});
test("待确认记录按服务器和账号隔离，不存令牌", () => {
  assert.notEqual(pendingKey(cfg), pendingKey({ ...cfg, username: "bob" }));
  assert.notEqual(pendingKey(cfg), pendingKey({ ...cfg, server: "https://other.invalid" }));
  assert.equal(pendingKey(cfg).includes(cfg.token), false);
  assert.throws(() => pendingKey({ ...cfg, username: undefined }));
});
test("恢复请求只保留身份，UNKNOWN 不清理", () => {
  const store = storage(),
    key = pendingKey(cfg);
  savePending(store, key, claim);
  assert.deepEqual(parsePending(store.getItem(key)), claim);
  assert.equal(terminal("UNKNOWN"), false);
  assert.equal(terminal("SOLD_OUT"), true);
  assert.equal(terminal("PRODUCT_CHANGED"), true);
});
test("已有请求不能被新编号覆盖，迟到回执不能清理新编号", () => {
  const store = storage(),
    key = pendingKey(cfg);
  savePending(store, key, claim);
  assert.throws(() => savePending(store, key, { ...claim, requestId: tx }));
  clearPending(store, key, tx);
  assert.deepEqual(parsePending(store.getItem(key)), claim);
  clearPending(store, key, id);
  assert.equal(store.getItem(key), null);
});
test("存储拒绝或不能回读时不允许提交身份", () => {
  assert.throws(() =>
    savePending(
      {
        /** 模拟尚未保存。 */
        getItem: () => null,
        /** 模拟存储空间不足。 */
        setItem: () => {
          throw new Error("quota");
        },
        /** 拒绝写入后无需清理。 */
        removeItem: () => {},
      },
      "key",
      claim,
    ),
  );
  assert.throws(() =>
    savePending(
      {
        /** 模拟写入后仍不能读取。 */
        getItem: () => null,
        /** 模拟浏览器静默丢弃写入。 */
        setItem: () => {},
        /** 无持久记录需要删除。 */
        removeItem: () => {},
      },
      "key",
      claim,
    ),
  );
});
test("损坏待确认记录不会被当成没有请求", () => {
  for (const raw of [
    "bad",
    "null",
    "{}",
    JSON.stringify({ ...claim, requestId: "BAD" }),
    JSON.stringify({ ...purchase, expectedDefinitionVersion: "01" }),
  ])
    assert.throws(() => parsePending(raw));
});
test("遮罩至少一秒，长请求不额外提前结束", () => {
  assert.equal(maskRemaining(100, 200), 900);
  assert.equal(maskRemaining(100, 1100), 0);
  assert.equal(maskRemaining(100, 3100), 0);
});
test("领取网络重试始终使用保存的原编号", async () => {
  const original = globalThis.fetch;
  const sent: string[] = [];
  globalThis.fetch = async (_input, init) => {
    sent.push(String(init?.body));
    return new Response(
      JSON.stringify({
        requestId: id,
        operation: "COIN_CLAIM",
        status: "SUCCEEDED",
        replayed: false,
        amount: "1",
        transactionId: tx,
        balanceAfter: "1",
        walletVersion: "1",
        completedAt: 1,
      }),
    );
  };
  try {
    await api.submit(cfg, claim);
    await api.submit(cfg, claim);
    assert.deepEqual(sent, [JSON.stringify({ requestId: id }), JSON.stringify({ requestId: id })]);
  } finally {
    globalThis.fetch = original;
  }
});
test("未提交可见性 UNKNOWN 与网络失败都不变成业务失败", async () => {
  await network(
    { requestId: id, operation: "COIN_CLAIM", status: "UNKNOWN", result: null },
    async () => {
      assert.equal((await api.resolve(cfg, claim)).status, "UNKNOWN");
    },
  );
  const original = globalThis.fetch;
  globalThis.fetch = async () => {
    throw new Error("offline");
  };
  try {
    await assert.rejects(
      api.submit(cfg, claim),
      (error: unknown) => error instanceof api.GrowthError && error.status === 0,
    );
  } finally {
    globalThis.fetch = original;
  }
});
test("错误编号、错误发币数或假成功回执均保持未确认", async () => {
  const row = {
    requestId: id,
    operation: "COIN_CLAIM",
    status: "SUCCEEDED",
    amount: "1",
    transactionId: tx,
    balanceAfter: "1",
    walletVersion: "1",
    completedAt: 1,
  };
  for (const change of [
    { requestId: tx },
    { amount: "2" },
    { transactionId: null },
    { balanceAfter: "0" },
  ])
    await network({ ...row, ...change }, async () => {
      await assert.rejects(api.submit(cfg, claim), api.GrowthError);
    });
});
test("商城允许扣后零余额，不能接受客户端未确认的版本和错误价格", async () => {
  const result = {
    orderId: tx,
    badgeCode: "cat_paw",
    name: "猫爪印",
    iconKey: "cat-paw",
    price: "1",
    definitionVersion: "1",
    chargedCoins: "1",
    transactionId: tx,
    balanceAfter: "0",
    walletVersion: "2",
    completedAt: 1,
  };
  const row = { requestId: id, status: "SUCCEEDED", result, replayed: false };
  await network(row, async () => {
    assert.equal((await api.submit(cfg, purchase)).status, "SUCCEEDED");
  });
  for (const change of [
    { chargedCoins: "2" },
    { badgeCode: "little_star" },
    { definitionVersion: "2" },
  ])
    await network({ ...row, result: { ...result, ...change } }, async () => {
      await assert.rejects(api.submit(cfg, purchase));
    });
});
test("商城确定失败不能带扣款或余额快照", async () => {
  const result = {
    orderId: tx,
    badgeCode: "cat_paw",
    name: "猫爪印",
    iconKey: "cat-paw",
    price: "1",
    definitionVersion: "1",
    chargedCoins: "0",
    transactionId: null,
    balanceAfter: null,
    walletVersion: null,
    completedAt: 1,
  };
  await network(
    { requestId: id, status: "INSUFFICIENT_BALANCE", result, replayed: false },
    async () => {
      assert.equal((await api.resolve(cfg, purchase)).status, "INSUFFICIENT_BALANCE");
    },
  );
  await network(
    {
      requestId: id,
      status: "SOLD_OUT",
      result: { ...result, chargedCoins: "1" },
      replayed: false,
    },
    async () => {
      await assert.rejects(api.resolve(cfg, purchase));
    },
  );
});
test("能力不完整或返回 HTML 时禁止伪装为可用服务", async () => {
  await network(
    { protocol: "growth-v1", currency: "BAIBAI_COIN", features: ["coin-claims"] },
    async () => {
      await assert.rejects(api.capabilities(cfg));
    },
  );
  await network("<html>bad gateway</html>", async () => {
    await assert.rejects(api.overview(cfg));
  });
});
test("登录和限流错误保留 HTTP 状态", async () => {
  await network(
    { error: "请重新登录" },
    async () => {
      await assert.rejects(
        api.pool(cfg),
        (e: unknown) => e instanceof api.GrowthError && e.status === 401,
      );
    },
    401,
  );
  await network(
    { error: "操作太快" },
    async () => {
      await assert.rejects(
        api.submit(cfg, claim),
        (e: unknown) => e instanceof api.GrowthError && e.status === 429,
      );
    },
    429,
  );
});
test("有界分页和展示版本严格校验", async () => {
  await network({ items: [], hasMore: true, nextAfterCode: null }, async () => {
    await assert.rejects(api.catalog(cfg));
  });
  await network({ badgeCode: "cat_paw", version: 1 }, async () => {
    await assert.rejects(api.setDisplay(cfg, "cat_paw", "0"));
  });
});
test("部分成就核对保留待确认项，不增加本地余额", async () => {
  await network(
    { awardedCoins: "1", complete: false, pendingCodes: ["first_plan"], evaluated: [] },
    async () => {
      const result = await api.refreshAchievements(cfg);
      assert.equal(result.complete, false);
      assert.deepEqual(result.pendingCodes, ["first_plan"]);
    },
  );
});
test("负流水只允许商城支出，不接受其他来源负数", async () => {
  const row = {
    id: tx,
    sourceType: "SHOP_PURCHASE",
    delta: "-1",
    balanceAfter: "0",
    walletVersion: "2",
    createdAt: 1,
  };
  await network({ items: [row], hasMore: false, nextBeforeVersion: null }, async () => {
    assert.equal((await api.transactions(cfg)).items[0].delta, "-1");
  });
  await network(
    { items: [{ ...row, sourceType: "ACHIEVEMENT" }], hasMore: false, nextBeforeVersion: null },
    async () => {
      await assert.rejects(api.transactions(cfg));
    },
  );
});
