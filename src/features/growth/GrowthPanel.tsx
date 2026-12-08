import { useCallback, useEffect, useRef, useState } from "react";
import { getSyncConfig } from "../../lib/syncEngine";
import { browserStorage } from "../../lib/browserStorage";
import { useConfirmation, type ConfirmAction } from "../../components/useConfirmation";
import * as api from "./api";
import {
  badgeIcon,
  beijingTime,
  clearPending,
  maskRemaining,
  parsePending,
  pendingKey,
  resultMessage,
  savePending,
  terminal,
} from "./model";
import type {
  Achievements,
  GrowthConfig,
  Mine,
  Overview,
  Page,
  PendingOperation,
  Pool,
  Product,
  Transactions,
} from "./types";
import "./growth.css";
import "../../components/diary.css";

/** 日历上的共用成长入口，同时显示云端已经佩戴的徽章。 */
export default function GrowthPanel() {
  const cfg = getSyncConfig();
  return <GrowthEntry key={JSON.stringify([cfg?.server, cfg?.username, cfg?.token])} cfg={cfg} />;
}

/** 账号或令牌变化时整体重建，旧账号响应不能落到新账号界面。 */
function GrowthEntry({ cfg }: { cfg: GrowthConfig | null }) {
  const [open, setOpen] = useState(false),
    [worn, setWorn] = useState<{ name: string; iconKey: string } | null>(null);
  const [changed, setChanged] = useState(0);
  const dialog = useRef<HTMLDialogElement>(null);
  const { confirm, confirmation } = useConfirmation();
  const active = useRef(false);
  useEffect(() => {
    if (open) dialog.current?.showModal();
    else dialog.current?.close();
  }, [open]);
  useEffect(() => {
    if (!cfg) return;
    const controller = new AbortController();
    void api
      .mine(cfg, undefined, controller.signal)
      .then((value) => {
        const selected = value.items.find((x) => x.badgeCode === value.display.badgeCode);
        if (controller.signal.aborted) return;
        setWorn(
          selected ?? (value.display.badgeCode ? { name: "我的徽章", iconKey: "badge" } : null),
        );
      })
      .catch(() => {
        if (!controller.signal.aborted) setWorn(null);
      });
    return () => controller.abort();
  }, [cfg?.server, cfg?.username, cfg?.token, changed]);
  /** 待确认身份已经持久化，关闭后仍能从同一账号继续核对。 */
  async function close() {
    if (
      active.current &&
      !(await confirm(
        "已有操作进行中或结果待确认。关闭后请求编号仍会保留，下次打开可继续核对。确定关闭？",
      ))
    )
      return;
    setOpen(false);
  }
  return (
    <>
      {confirmation}
      <button className="timeline-entry growth-entry" onClick={() => setOpen(true)}>
        <span>✦ 成长小屋</span>
        {worn && (
          <span className="growth-worn" title={"正在展示 · " + worn.name}>
            {badgeIcon(worn.iconKey)} {worn.name}
          </span>
        )}
        <small>
          {worn ? (
            <>
              <span aria-hidden="true">{badgeIcon(worn.iconKey)}</span> 正在展示 · {worn.name}
            </>
          ) : (
            "白白币 · 成就 · 徽章 →"
          )}
        </small>
      </button>
      <dialog
        ref={dialog}
        className="diary-dialog growth-dialog"
        aria-labelledby="growth-title"
        onCancel={(event) => {
          event.preventDefault();
          void close();
        }}
        onClose={() => setOpen(false)}
      >
        <header className="growth-heading">
          <div>
            <small>咪记 · 一点一滴，都有回响</small>
            <h2 id="growth-title">把日子过成小小成就 ✦</h2>
          </div>
          <button aria-label="关闭成长小屋" onClick={() => void close()}>
            ×
          </button>
        </header>
        {open &&
          (cfg ? (
            <GrowthDashboard
              cfg={cfg}
              confirm={confirm}
              onActive={(value) => {
                active.current = value;
              }}
              onChanged={() => setChanged((x) => x + 1)}
            />
          ) : (
            <p className="growth-message">
              请先登录账号，再领取白白币和收集徽章。本地日历照常使用。
            </p>
          ))}
      </dialog>
    </>
  );
}

/** 一次仅处理一个资金请求，恢复后先查询，所有权和余额始终重新读云端。 */
export function GrowthDashboard({
  cfg,
  confirm,
  onActive,
  onChanged,
}: {
  cfg: GrowthConfig;
  confirm: ConfirmAction;
  /** 通知外层保留进行中和待确认请求的关闭保护。 */
  onActive: (active: boolean) => void;
  /** 通知日历重新读取当前展示徽章。 */
  onChanged: () => void;
}) {
  const [tab, setTab] = useState("coins"),
    [overview, setOverview] = useState<Overview | null>(null),
    [pool, setPool] = useState<Pool | null>(null);
  const [products, setProducts] = useState<Page<Product> | null>(null),
    [mine, setMine] = useState<Mine | null>(null),
    [achievements, setAchievements] = useState<Achievements | null>(null),
    [ledger, setLedger] = useState<Transactions | null>(null);
  const [ready, setReady] = useState(false),
    [loading, setLoading] = useState(false),
    [busy, setBusy] = useState(false),
    [message, setMessage] = useState(""),
    [storageError, setStorageError] = useState("");
  const [pending, setPending] = useState<PendingOperation | null>(null),
    [waitUntil, setWaitUntil] = useState(0),
    [now, setNow] = useState(Date.now());
  const gate = useRef(false),
    pendingRef = useRef<PendingOperation | null>(null),
    controller = useRef(new AbortController());
  const key = useRef("");
  /** 错误不清空待确认身份；401、429、503 都不伪造资金终态。 */
  const fail = useCallback((error: unknown) => {
    if (controller.current.signal.aborted) return;
    setMessage(error instanceof Error ? error.message : "操作暂未完成，请保留原请求编号核对。");
    if (error instanceof api.GrowthError && error.retryAfter)
      setWaitUntil(Date.now() + error.retryAfter * 1000);
  }, []);
  /** 同时更新引用与状态，阻止连续点击在 React 提交前重复发起。 */
  const remember = useCallback((value: PendingOperation | null) => {
    pendingRef.current = value;
    setPending(value);
  }, []);
  /** 核对完成后通知日历刷新当前佩戴信息。 */
  const loadCore = useCallback(async () => {
    const signal = controller.current.signal;
    const results = await Promise.allSettled([
      api.overview(cfg, signal),
      api.pool(cfg, signal),
      api.catalog(cfg, undefined, signal),
      api.mine(cfg, undefined, signal),
    ]);
    if (signal.aborted) return;
    const [o, p, c, m] = results;
    if (o.status === "fulfilled") setOverview(o.value);
    else fail(o.reason);
    if (p.status === "fulfilled") setPool(p.value);
    else fail(p.reason);
    if (c.status === "fulfilled") setProducts(c.value);
    else fail(c.reason);
    if (m.status === "fulfilled") {
      setMine(m.value);
      onChanged();
    } else fail(m.reason);
  }, [cfg.server, cfg.token, fail, onChanged]);
  /** 只有经过协议校验的确定终态才清理原编号。 */
  async function accept(value: Awaited<ReturnType<typeof api.resolve>>, op: PendingOperation) {
    if (controller.current.signal.aborted) return;
    setMessage(resultMessage(value.status));
    if (terminal(value.status)) {
      try {
        clearPending(browserStorage, key.current, op.requestId);
        remember(null);
      } catch (error) {
        setStorageError("结果已确认，但请求记录清理失败，请保留编号后重试。");
        fail(error);
      }
      await loadCore();
      setLedger(null);
    }
  }
  /** 在浏览器跨标签互斥锁内重新读取待确认身份，防止覆盖另一窗口的请求编号。 */
  async function exclusive(action: () => Promise<void>) {
    if (!navigator.locks)
      throw new Error("当前浏览器不支持安全提交，请使用新版浏览器或咪记客户端。");
    await navigator.locks.request(key.current, { ifAvailable: true }, async (lock) => {
      if (!lock) throw new Error("另一个窗口正在处理此账号的操作，请稍后核对。");
      await action();
    });
  }
  /** 用户主动发起一次新请求，先保存身份，再进行网络写入。 */
  async function start(product?: Product) {
    if (gate.current || pendingRef.current || storageError || !ready) return;
    if (
      product &&
      !(await confirm(
        `花费 ${product.price} 枚白白币购买「${product.name}」？每种徽章全服仅有一枚，购买后不退换。`,
      ))
    )
      return;
    if (gate.current || pendingRef.current) return;
    gate.current = true;
    setBusy(true);
    const started = performance.now();
    try {
      await exclusive(async () => {
        const previous = parsePending(browserStorage.getItem(key.current));
        if (previous) {
          remember(previous);
          throw new Error("已有待确认操作，请先核对原请求。");
        }
        const op: PendingOperation = product
          ? {
              kind: "purchase",
              requestId: crypto.randomUUID(),
              createdAt: Date.now(),
              badgeCode: product.code,
              expectedDefinitionVersion: product.definitionVersion,
            }
          : { kind: "claim", requestId: crypto.randomUUID(), createdAt: Date.now() };
        savePending(browserStorage, key.current, op);
        remember(op);
        await accept(await api.submit(cfg, op, controller.current.signal), op);
      });
    } catch (error) {
      fail(error);
    } finally {
      await new Promise((resolve) =>
        setTimeout(resolve, maskRemaining(started, performance.now())),
      );
      gate.current = false;
      if (!controller.current.signal.aborted) setBusy(false);
    }
  }
  /** 查询原结果或显式重试原请求，永不在异常后生成新 UUID。 */
  async function resolvePending(retry = false) {
    const op = pendingRef.current;
    if (!op || gate.current) return;
    gate.current = true;
    setBusy(true);
    const started = performance.now();
    try {
      await exclusive(async () => {
        if (retry) savePending(browserStorage, key.current, op);
        await accept(
          await (retry
            ? api.submit(cfg, op, controller.current.signal)
            : api.resolve(cfg, op, controller.current.signal)),
          op,
        );
      });
    } catch (error) {
      fail(error);
    } finally {
      await new Promise((resolve) =>
        setTimeout(resolve, maskRemaining(started, performance.now())),
      );
      gate.current = false;
      if (!controller.current.signal.aborted) setBusy(false);
    }
  }
  /** 一次初始化能力与云端快照，恢复时只查询，不自动重新抢币。 */
  useEffect(() => {
    const scope = new AbortController();
    controller.current = scope;
    try {
      key.current = pendingKey(cfg);
      remember(parsePending(browserStorage.getItem(key.current)));
    } catch (error) {
      setStorageError(
        error instanceof Error ? error.message : "无法保存请求编号，暂不能领取或购买。",
      );
    }
    void api
      .capabilities(cfg, scope.signal)
      .then(async () => {
        if (!scope.signal.aborted) {
          setReady(true);
          await loadCore();
          if (pendingRef.current) await resolvePending();
        }
      })
      .catch((error) => {
        if (!scope.signal.aborted) fail(error);
      });
    /** 跨窗口的待确认状态改变时刷新，不能覆盖已有未完成操作。 */
    const storageChanged = () => {
      try {
        remember(parsePending(browserStorage.getItem(key.current)));
      } catch (error) {
        fail(error);
      }
    };
    window.addEventListener("storage", storageChanged);
    return () => {
      scope.abort();
      window.removeEventListener("storage", storageChanged);
    };
  }, []);
  useEffect(() => {
    onActive(busy || !!pending);
  }, [busy, pending, onActive]);
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);
  /** 只在页面打开且到达服务器给出的发行边界时刷新一次，不靠本地增加余额。 */
  useEffect(() => {
    if (!pool) return;
    const delay = Math.min(2147483647, Math.max(1000, pool.nextReleaseAt - pool.observedAt + 1000));
    const id = setTimeout(() => void loadCore(), delay);
    return () => clearTimeout(id);
  }, [pool?.nextReleaseAt, pool?.observedAt]);
  useEffect(() => {
    if (!ready) return;
    if (tab === "achievements" && !achievements)
      void api.achievements(cfg, controller.current.signal).then(setAchievements).catch(fail);
    if (tab === "ledger" && !ledger)
      void api.transactions(cfg, undefined, controller.current.signal).then(setLedger).catch(fail);
  }, [tab, ready, achievements, ledger]);
  /** 手工刷新读取最新状态，不隐式解锁或发放成就奖励。 */
  async function refresh() {
    if (loading || busy) return;
    setLoading(true);
    setMessage("");
    try {
      await api.capabilities(cfg, controller.current.signal);
      setReady(true);
      await loadCore();
      if (tab === "achievements")
        setAchievements(await api.achievements(cfg, controller.current.signal));
      if (tab === "ledger")
        setLedger(await api.transactions(cfg, undefined, controller.current.signal));
    } catch (error) {
      fail(error);
    } finally {
      if (!controller.current.signal.aborted) setLoading(false);
    }
  }
  /** 显式刷新才核对成就，部分完成保留待确认提示。 */
  async function evaluate() {
    if (gate.current || pendingRef.current) return;
    gate.current = true;
    setBusy(true);
    try {
      const result = await api.refreshAchievements(cfg, controller.current.signal);
      setMessage(
        result.complete
          ? `核对完成，本次新增 ${result.awardedCoins} 枚白白币。`
          : `已确认 ${result.awardedCoins} 枚奖励，仍有 ${result.pendingCodes.length} 项待确认，请稍后再次核对。`,
      );
      setAchievements(await api.achievements(cfg, controller.current.signal));
      await loadCore();
      setLedger(null);
    } catch (error) {
      fail(error);
    } finally {
      gate.current = false;
      if (!controller.current.signal.aborted) setBusy(false);
    }
  }
  /** 使用当前展示版本，冲突只刷新，不自动覆盖别人设备的新设置。 */
  async function wear(code: string | null) {
    if (!mine || gate.current) return;
    gate.current = true;
    setBusy(true);
    try {
      await api.setDisplay(cfg, code, mine.display.version, controller.current.signal);
      setMessage(code ? "徽章已展示在日历入口。" : "已取消展示，徽章仍然属于你。");
      await loadCore();
    } catch (error) {
      fail(error);
      if (error instanceof api.GrowthError && error.status === 409) await loadCore();
    } finally {
      gate.current = false;
      if (!controller.current.signal.aborted) setBusy(false);
    }
  }
  /** 有界追加目录或本人徽章页，游标由服务器返回。 */
  async function more(kind: "products" | "mine" | "ledger") {
    if (loading) return;
    setLoading(true);
    try {
      if (kind === "products" && products?.nextAfterCode) {
        const next = await api.catalog(cfg, products.nextAfterCode, controller.current.signal);
        setProducts({ ...next, items: [...products.items, ...next.items] });
      }
      if (kind === "mine" && mine?.nextAfterCode) {
        const next = await api.mine(cfg, mine.nextAfterCode, controller.current.signal);
        setMine({ ...next, items: [...mine.items, ...next.items] });
      }
      if (kind === "ledger" && ledger?.nextBeforeVersion) {
        const next = await api.transactions(
          cfg,
          ledger.nextBeforeVersion,
          controller.current.signal,
        );
        setLedger({ ...next, items: [...ledger.items, ...next.items] });
      }
    } catch (error) {
      fail(error);
    } finally {
      if (!controller.current.signal.aborted) setLoading(false);
    }
  }
  const blocked = busy || !!pending || !!storageError || !ready || now < waitUntil;
  const unlocked = new Map(achievements?.unlocked.map((x) => [x.code, x]));
  return (
    <section className="growth" aria-busy={busy}>
      <div className="growth-wallet">
        <div>
          <small>我的白白币</small>
          <strong>
            {overview?.balance ?? "—"}
            <span> 枚</span>
          </strong>
        </div>
        <div>
          <small>已解锁成就</small>
          <strong>
            {overview?.unlockedAchievementCount ?? "—"}
            <span> 项</span>
          </strong>
        </div>
        <button onClick={() => void refresh()} disabled={loading || busy}>
          {loading ? "读取中…" : "↻ 刷新云端"}
        </button>
      </div>
      <nav className="growth-tabs" aria-label="成长功能">
        {[
          ["coins", "◉ 白白币"],
          ["achievements", "✦ 成就"],
          ["shop", "🏅 徽章"],
          ["ledger", "↗ 流水"],
        ].map(([key, label]) => (
          <button key={key} disabled={busy} aria-pressed={tab === key} onClick={() => setTab(key)}>
            {label}
          </button>
        ))}
      </nav>
      {message && (
        <p className="growth-message" role="status">
          {message}
        </p>
      )}
      {storageError && (
        <p className="growth-warning" role="alert">
          {storageError}
        </p>
      )}
      {pending && (
        <aside className="growth-pending">
          <strong>有一笔{pending.kind === "claim" ? "领取" : "购买"}等待核对</strong>
          <p>未查到结果不代表失败。新操作已暂停，请使用原编号核对或重试。</p>
          <code>{pending.requestId}</code>
          <div>
            <button disabled={busy || !ready} onClick={() => void resolvePending()}>
              核对原请求
            </button>
            <button
              disabled={busy || !ready || now < waitUntil}
              onClick={() => void resolvePending(true)}
            >
              用原编号重试{now < waitUntil ? `（${Math.ceil((waitUntil - now) / 1000)}秒）` : ""}
            </button>
          </div>
        </aside>
      )}
      {!ready && (
        <p className="growth-empty">
          {message ? "暂时无法连接成长服务。可以刷新重试，原有日历不受影响。" : "正在连接成长小屋…"}
        </p>
      )}
      {tab === "coins" && (
        <div className="growth-pool">
          <span className="growth-coin" aria-hidden="true">
            白
          </span>
          <small>全服务器共享 · 先到先得</small>
          <h3>
            今天的小幸运，还有 <b>{pool?.available ?? "—"}</b> 枚
          </h3>
          <p>每天北京时间 07:00 增加 1 枚，没被领走的会累积。每次领取 1 枚，可以连续参与。</p>
          <button
            className="growth-primary"
            disabled={blocked || !pool || (pool.available === "0" && pool.issuanceCaughtUp)}
            onClick={() => void start()}
          >
            {" "}
            {busy
              ? "正在核对…"
              : pool?.available === "0" && pool.issuanceCaughtUp
                ? "这一轮已领完"
                : "抢一枚白白币"}
          </button>
          <small>
            {pool
              ? `下次补充：${beijingTime(pool.nextReleaseAt)}（北京时间）${pool.issuanceCaughtUp ? "" : " · 到期发行正在补齐"}`
              : "等待云端库存"}
          </small>
          <p className="growth-footnote">成就奖励额外发放，不消耗这里的共享库存。</p>
        </div>
      )}
      {tab === "achievements" && (
        <>
          <div className="growth-section-heading">
            <div>
              <h3>认真生活，都算数</h3>
              <p>先同步日历和日记，再核对成就奖励。已领取的奖励不会重复发放。</p>
            </div>
            <button className="growth-primary" disabled={blocked} onClick={() => void evaluate()}>
              核对并领取奖励
            </button>
          </div>
          <div className="growth-cards">
            {achievements?.definitions.map((item) => {
              const history = unlocked.get(item.code),
                value =
                  item.metricType === "PLAN_COMPLETED_COUNT"
                    ? achievements.progress.completedPlanCount
                    : achievements.progress.diaryEntryCount;
              return (
                <article className={history ? "is-earned" : ""} key={item.code}>
                  <span className="growth-card-icon">{history ? "🏅" : "✦"}</span>
                  <h4>{history?.name ?? item.name}</h4>
                  <p>{item.description}</p>
                  <strong>
                    {history
                      ? `已解锁 · +${history.rewardCoins} 白白币`
                      : `${Math.min(value, item.targetValue)} / ${item.targetValue} · 奖励 ${item.rewardCoins} 枚`}
                  </strong>
                  <progress
                    aria-label={item.name + "进度"}
                    value={history ? item.targetValue : Math.min(value, item.targetValue)}
                    max={item.targetValue}
                  />
                  {history && <small>{beijingTime(history.unlockedAt)} 解锁</small>}
                </article>
              );
            })}
          </div>
          {achievements?.unlocked
            .filter((x) => !achievements.definitions.some((d) => d.code === x.code))
            .map((x) => (
              <p className="growth-message" key={x.code}>
                🏅 {x.name} · 历史成就保留 · +{x.rewardCoins} 枚
              </p>
            ))}
          {!achievements && <p className="growth-empty">成就进度尚未读取，请刷新云端重试。</p>}
        </>
      )}
      {tab === "shop" && (
        <>
          <div className="growth-section-heading">
            <div>
              <h3>给日历别上一枚徽章</h3>
              <p>每种全服仅一枚，售出后不补货。购买成功后可以随时选择展示。</p>
            </div>
          </div>
          <div className="growth-cards">
            {products?.items.map((item) => (
              <article key={item.code}>
                <span className="growth-card-icon">{badgeIcon(item.iconKey)}</span>
                <h4>{item.name}</h4>
                <p>{item.description}</p>
                <strong>
                  {item.price} 枚白白币 · {item.soldOut ? "已售罄" : "全服仅 1 枚"}
                </strong>
                <button
                  className="growth-primary"
                  disabled={blocked || item.soldOut}
                  onClick={() => void start(item)}
                >
                  {item.soldOut ? "已售罄" : "购买徽章"}
                </button>
              </article>
            ))}
          </div>
          {products?.hasMore && (
            <button disabled={loading} onClick={() => void more("products")}>
              更多徽章
            </button>
          )}
          <div className="growth-section-heading">
            <h3>我的徽章</h3>
            {mine?.display.badgeCode && (
              <button disabled={busy} onClick={() => void wear(null)}>
                取消展示
              </button>
            )}
          </div>
          <div className="growth-owned">
            {mine?.items.map((item) => (
              <article key={item.badgeCode}>
                <span aria-hidden="true">{badgeIcon(item.iconKey)}</span>
                <div>
                  <strong>{item.name}</strong>
                  <small>{beijingTime(item.acquiredAt)} 收集</small>
                </div>
                <button
                  disabled={busy || mine.display.badgeCode === item.badgeCode}
                  onClick={() => void wear(item.badgeCode)}
                >
                  {mine.display.badgeCode === item.badgeCode ? "正在展示" : "展示徽章"}
                </button>
              </article>
            ))}
          </div>
          {mine?.hasMore && (
            <button disabled={loading} onClick={() => void more("mine")}>
              更多已购徽章
            </button>
          )}
          {mine?.items.length === 0 && (
            <p className="growth-empty">还没有收集到徽章，先攒一点白白币吧。</p>
          )}
        </>
      )}
      {tab === "ledger" && (
        <>
          <h3>每一枚，都有来处</h3>
          <div className="growth-ledger">
            {ledger?.items.map((item) => (
              <article key={item.id}>
                <div>
                  <strong>
                    {
                      {
                        ACHIEVEMENT: "成就奖励",
                        POOL_CLAIM: "抢领白白币",
                        SHOP_PURCHASE: "购买徽章",
                      }[item.sourceType]
                    }
                  </strong>
                  <small>
                    {beijingTime(item.createdAt)} · 当时余额 {item.balanceAfter}
                  </small>
                </div>
                <b className={item.delta.startsWith("-") ? "is-debit" : ""}>
                  {item.delta.startsWith("-") ? "" : "+"}
                  {item.delta}
                </b>
              </article>
            ))}
          </div>
          {ledger?.hasMore && (
            <button disabled={loading} onClick={() => void more("ledger")}>
              更早的流水
            </button>
          )}
          {ledger?.items.length === 0 && (
            <p className="growth-empty">还没有白白币流水，下一次小小进步值得记录。</p>
          )}
        </>
      )}
      {busy && (
        <div className="growth-mask" role="status" aria-live="polite">
          <span>✦</span>
          <strong>正在和云端核对…</strong>
          <small>请稍候，不需要重复点击</small>
        </div>
      )}
    </section>
  );
}
