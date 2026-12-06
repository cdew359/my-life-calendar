import { useCallback, useEffect, useRef, useState } from "react";
import { getSyncConfig } from "../../lib/syncEngine";
import * as api from "./api";
import { useConfirmation, type ConfirmAction } from "../../components/useConfirmation";
import {
  createAttempt,
  formatMoney,
  RequestScope,
  shanghaiToday,
  validAmount,
  scopeLabel,
} from "./model";
import type {
  BookkeepingConfig,
  Category,
  CreateInput,
  Ledger,
  MonthlyStatistics,
  Transaction,
  TransactionInput,
  TransactionPage,
  TransactionType,
  TransactionScope,
  ScopeFilter,
} from "./types";
import "./bookkeeping.css";
import "../../components/diary.css";
import "../../components/timeline.css";

/** 网页与客户端共用的个人记账入口，关闭后不持久化账号或表单。 */
export default function BookkeepingPanel() {
  const { confirm, confirmation } = useConfirmation();
  const dialog = useRef<HTMLDialogElement>(null),
    dirty = useRef(false);
  const [open, setOpen] = useState(false);
  const cfg = getSyncConfig();
  /** 把未保存状态交给弹窗与浏览器离开保护。 */
  const markDirty = useCallback((value: boolean) => {
    dirty.current = value;
  }, []);
  /** 关闭前确认未保存内容，避免误操作丢弃。 */
  const close = useCallback(async () => {
    if (dirty.current && !(await confirm("仍有未保存内容或尚未确认的请求结果，确定关闭？"))) return;
    dirty.current = false;
    setOpen(false);
  }, [confirm]);
  useEffect(() => {
    if (open) dialog.current?.showModal();
    else dialog.current?.close();
  }, [open]);
  useEffect(() => {
    const controller = new AbortController();
    window.addEventListener(
      "beforeunload",
      (event) => {
        if (dirty.current) {
          event.preventDefault();
          event.returnValue = "";
        }
      },
      { signal: controller.signal },
    );
    return () => controller.abort();
  }, []);
  return (
    <>
      {confirmation}
      <button className="timeline-entry bookkeeping-entry" onClick={() => setOpen(true)}>
        <span>🐾 记一笔 / 看账本</span>
        <small>生活的小收支，心里有本账 →</small>
      </button>
      <dialog
        ref={dialog}
        className="diary-dialog bookkeeping-dialog"
        aria-labelledby="bookkeeping-title"
        onCancel={(event) => {
          event.preventDefault();
          close();
        }}
        onClose={() => {
          dirty.current = false;
          setOpen(false);
        }}
      >
        <header className="timeline-heading">
          <div>
            <small>咪记 · 个人账本</small>
            <h2 id="bookkeeping-title">给生活记一笔 🐱</h2>
          </div>
          <button aria-label="关闭记账" onClick={close}>
            ×
          </button>
        </header>
        {open &&
          (cfg ? (
            <BookkeepingDashboard
              key={JSON.stringify([cfg.server, cfg.username, cfg.token])}
              cfg={cfg}
              onDirtyChange={markDirty}
              confirm={confirm}
            />
          ) : (
            <p className="diary-message">请先登录账号，再使用个人云端账本。</p>
          ))}
      </dialog>
    </>
  );
}

/** 以账号、月份和筛选为读取上下文，迟到响应不能覆盖新页面。 */
function BookkeepingDashboard({
  cfg,
  onDirtyChange,
  confirm,
}: {
  cfg: BookkeepingConfig;
  /** 将当前表单和进行中请求的状态报告给关闭保护。 */
  onDirtyChange: (value: boolean) => void;
  confirm: ConfirmAction;
}) {
  const [ledger, setLedger] = useState<Ledger | null>(null),
    [month, setMonth] = useState(shanghaiToday().slice(0, 7));
  const [type, setType] = useState<"" | TransactionType>(""),
    [scope, setScope] = useState<"" | ScopeFilter>(""),
    [category, setCategory] = useState(""),
    [page, setPage] = useState(1);
  const [list, setList] = useState<TransactionPage | null>(null),
    [stats, setStats] = useState<MonthlyStatistics | null>(null);
  const [message, setMessage] = useState(""),
    [initializing, setInitializing] = useState(true),
    [loading, setLoading] = useState(false),
    [refresh, setRefresh] = useState(0);
  const [editing, setEditing] = useState<Transaction | null | undefined>(undefined),
    [dirty, setDirty] = useState(false),
    [busy, setBusy] = useState(false);
  const [initializationRetry, setInitializationRetry] = useState(0),
    [editorRevision, setEditorRevision] = useState(0);
  const reads = useRef(new RequestScope()),
    writes = useRef(new RequestScope());
  useEffect(() => {
    onDirtyChange(dirty || busy);
    return () => onDirtyChange(false);
  }, [dirty, busy, onDirtyChange]);
  useEffect(() => {
    const scope = new RequestScope(),
      context = scope.next();
    setInitializing(true);
    setMessage("");
    void (async () => {
      try {
        await api.capabilities(cfg, context.signal);
        const result = await api.initialize(cfg, context.signal);
        if (context.isCurrent()) setLedger(result);
      } catch (error) {
        if (context.isCurrent())
          setMessage(error instanceof Error ? error.message : "账本初始化失败");
      } finally {
        if (context.isCurrent()) setInitializing(false);
      }
    })();
    return () => scope.cancel();
  }, [cfg.server, cfg.token, initializationRetry]);
  useEffect(() => {
    if (!ledger) return;
    const context = reads.current.next();
    setLoading(true);
    setMessage("");
    void Promise.all([
      api.transactions(
        cfg,
        {
          month,
          type: type || undefined,
          categoryId: category || undefined,
          page,
          scope: scope || undefined,
        },
        context.signal,
      ),
      api.monthly(cfg, month, context.signal, scope || undefined),
    ])
      .then(([items, summary]) => {
        if (context.isCurrent()) {
          setList(items);
          setStats(summary);
        }
      })
      .catch((error) => {
        if (context.isCurrent())
          setMessage(
            "刷新失败，显示内容可能不是最新的。" +
              (error instanceof Error ? error.message : "请重试。"),
          );
      })
      .finally(() => {
        if (context.isCurrent()) setLoading(false);
      });
    return () => reads.current.cancel();
  }, [ledger, cfg.server, cfg.token, month, type, category, scope, page, refresh]);
  useEffect(() => () => writes.current.cancel(), []);
  /** 切换编辑对象时明确处理已有表单。 */
  async function selectEditor(row: Transaction | null) {
    if ((dirty || busy) && !(await confirm("当前内容尚未保存或结果未确认，确定放弃并切换？")))
      return;
    writes.current.cancel();
    setBusy(false);
    setDirty(false);
    setEditorRevision((value) => value + 1);
    setEditing(row);
  }
  /** 删除使用列表版本，失败保留旧内容并要求核对。 */
  async function deleteRow(row: Transaction) {
    if (
      !(await confirm(
        "确定删除这笔" +
          (row.type === "INCOME" ? "收入" : "支出") +
          " ¥" +
          formatMoney(row.amount) +
          "？删除后不能撤销。",
      ))
    )
      return;
    const context = writes.current.next();
    setBusy(true);
    setMessage("");
    try {
      await api.remove(cfg, row.id, row.version, context.signal);
      if (context.isCurrent()) setRefresh((value) => value + 1);
    } catch (error) {
      if (context.isCurrent())
        setMessage(error instanceof Error ? error.message : "删除失败，未更新显示内容。");
    } finally {
      if (context.isCurrent()) setBusy(false);
    }
  }
  /** 未保存表单取消前确认，清理本次请求和内存。 */
  async function cancelEditor() {
    if ((dirty || busy) && !(await confirm("内容尚未保存或请求结果未确认，确定取消？"))) return;
    setEditing(undefined);
    setDirty(false);
    setBusy(false);
  }
  const visibleStats = stats?.month === month ? stats : null;
  if (initializing)
    return (
      <p className="diary-message" role="status">
        🐾 正在打开你的个人账本…
      </p>
    );
  if (!ledger)
    return (
      <div role="alert" className="diary-message">
        {message}
        <button onClick={() => setInitializationRetry((value) => value + 1)}>重新打开账本</button>
      </div>
    );
  return (
    <section className="bookkeeping" aria-label="个人账本">
      <div className="book-toolbar">
        <label>
          月份
          <input
            aria-label="账本月份"
            type="month"
            min="1000-01"
            max="9999-12"
            value={month}
            disabled={busy}
            onChange={(event) => {
              if (!event.target.value) return;
              reads.current.cancel();
              setMonth(event.target.value);
              setPage(1);
              setList(null);
              setStats(null);
            }}
          />
        </label>
        <label>
          收支归属
          <select
            aria-label="收支归属筛选"
            value={scope}
            disabled={busy}
            onChange={(event) => {
              reads.current.cancel();
              setScope(event.target.value as "" | ScopeFilter);
              setPage(1);
              setList(null);
              setStats(null);
            }}
          >
            <option value="">全部归属</option>
            <option value="FAMILY">家庭开销</option>
            <option value="PERSONAL">个人开销</option>
            <option value="UNCLASSIFIED">待分类</option>
          </select>
        </label>
        <button disabled={busy} onClick={() => setRefresh((value) => value + 1)}>
          刷新核对
        </button>
        <button className="book-primary" disabled={busy} onClick={() => selectEditor(null)}>
          ＋ 记一笔
        </button>
      </div>
      <p className="book-caption">
        人民币 · {scope ? scopeLabel(scope === "UNCLASSIFIED" ? null : scope) : "全部归属"}
        整月汇总，与下方收支、分类筛选和分页无关；结余不代表账户余额。
      </p>
      <div className="book-summary">
        {[
          ["收入", visibleStats?.income],
          ["支出", visibleStats?.expense],
          ["结余", visibleStats?.net],
        ].map(([label, amount]) => (
          <article key={label}>
            <span>{label}</span>
            <strong>¥ {amount ? formatMoney(amount) : "—"}</strong>
          </article>
        ))}
      </div>
      {message && (
        <p className="diary-message" role="alert">
          {message}
        </p>
      )}
      {loading && <p role="status">正在刷新，当前展示可能是上次读取的内容…</p>}
      {editing !== undefined && (
        <TransactionEditor
          key={(editing?.id ?? "new") + ":" + editorRevision}
          cfg={cfg}
          row={editing}
          categories={ledger.categories}
          onDirty={setDirty}
          onBusy={setBusy}
          onCancel={cancelEditor}
          onSaved={() => {
            setEditing(undefined);
            setDirty(false);
            setRefresh((value) => value + 1);
          }}
        />
      )}
      <div className="book-filters">
        <label>
          收支
          <select
            value={type}
            disabled={busy}
            onChange={(event) => {
              reads.current.cancel();
              setType(event.target.value as "" | TransactionType);
              setCategory("");
              setPage(1);
              setList(null);
            }}
          >
            <option value="">全部</option>
            <option value="EXPENSE">支出</option>
            <option value="INCOME">收入</option>
          </select>
        </label>
        <label>
          分类
          <select
            value={category}
            disabled={busy}
            onChange={(event) => {
              reads.current.cancel();
              setCategory(event.target.value);
              setPage(1);
              setList(null);
            }}
          >
            <option value="">全部分类</option>
            {ledger.categories
              .filter((c) => !type || c.type === type)
              .map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
          </select>
        </label>
      </div>
      <div className="book-transactions" aria-busy={loading}>
        {list?.items.map((row) => (
          <article className="book-row" key={row.id}>
            <div>
              <b>{ledger.categories.find((c) => c.id === row.categoryId)?.name ?? "分类"}</b>
              <small>
                {row.occurredOn} ·{" "}
                <span className={"book-scope book-scope-" + (row.scope ?? "pending")}>
                  {scopeLabel(row.scope)}
                </span>
              </small>
              {row.remark && <p>{row.remark}</p>}
            </div>
            <strong className={row.type === "INCOME" ? "book-income" : "book-expense"}>
              {row.type === "INCOME" ? "+" : "−"} ¥{formatMoney(row.amount)}
            </strong>
            <div className="book-row-actions">
              <button disabled={busy} onClick={() => selectEditor(row)}>
                修改
              </button>
              <button disabled={busy || editing !== undefined} onClick={() => void deleteRow(row)}>
                删除
              </button>
            </div>
          </article>
        ))}
        {list?.items.length === 0 && (
          <p className="book-empty">🐱 这个筛选下还没有记录，记下生活中的第一笔吧。</p>
        )}
      </div>
      <nav className="book-pagination" aria-label="流水分页">
        <button
          disabled={!list || page === 1 || loading || busy}
          onClick={() => {
            setPage((value) => value - 1);
            setList(null);
          }}
        >
          上一页
        </button>
        <span>
          第 {page} 页 · 共 {list?.total ?? "—"} 笔
        </span>
        <button
          disabled={!list || page * list.pageSize >= list.total || loading || busy}
          onClick={() => {
            setPage((value) => value + 1);
            setList(null);
          }}
        >
          下一页
        </button>
      </nav>
      <section className="book-distribution" aria-label="整月支出分类">
        <h3>
          {scope ? scopeLabel(scope === "UNCLASSIFIED" ? null : scope) + " · " : ""}
          整月支出都去哪了？
        </h3>
        {visibleStats?.expenseByCategory.map((item) => (
          <div key={item.categoryId}>
            <span>
              {item.name} · {item.count} 笔
            </span>
            <b>
              ¥ {formatMoney(item.amount)} · {item.percentage}%
            </b>
            <meter
              min="0"
              max="100"
              value={Number(item.percentage)}
              aria-label={item.name + "支出占比"}
            />
          </div>
        ))}
        {visibleStats?.expenseByCategory.length === 0 && <p>本月还没有支出。</p>}
      </section>
    </section>
  );
}

/** 单笔在线表单，失败保留内容和新增请求身份，成功后才关闭。 */
function TransactionEditor({
  cfg,
  row,
  categories,
  onDirty,
  onBusy,
  onSaved,
  onCancel,
}: {
  cfg: BookkeepingConfig;
  row: Transaction | null;
  categories: Category[];
  /** 报告表单是否包含未保存内容。 */
  onDirty: (value: boolean) => void;
  /** 锁定影响请求上下文的其他操作。 */
  onBusy: (value: boolean) => void;
  /** 服务端确认写入后通知重新读取列表与统计。 */
  onSaved: () => void;
  /** 交由父页面确认取消。 */
  onCancel: () => void;
}) {
  const [draft, setDraft] = useState<TransactionInput>(() => ({
    scope: row?.scope ?? "",
    type: row?.type ?? "EXPENSE",
    amount: row?.amount ?? "",
    categoryId: row?.categoryId ?? categories.find((c) => c.type === "EXPENSE")?.id ?? "",
    occurredOn: row?.occurredOn ?? shanghaiToday(),
    remark: row?.remark ?? "",
  }));
  const [busy, setBusy] = useState(false),
    [message, setMessage] = useState(""),
    [uncertain, setUncertain] = useState(false);
  const attempt = useRef<CreateInput | null>(null),
    scope = useRef(new RequestScope()),
    alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
      scope.current.cancel();
      onBusy(false);
    };
  }, [onBusy]);
  /** 任何输入变更都标为未保存，类型切换同时选择匹配分类。 */
  function change(patch: Partial<TransactionInput>) {
    setDraft((value) => ({ ...value, ...patch }));
    onDirty(true);
  }
  /** 校验普通正金额，复用未确认的新增身份，成功响应之后再刷新。 */
  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (busy) return;
    if (!draft.scope) {
      setMessage("请选择家庭开销或个人开销归属。");
      return;
    }
    if (!validAmount(draft.amount)) {
      setMessage("请输入0.01～99,999,999.99元，最多两位小数。");
      return;
    }
    const context = scope.current.next();
    setBusy(true);
    onBusy(true);
    onDirty(true);
    setMessage("");
    try {
      if (row)
        await api.update(cfg, row.id, { ...draft, expectedVersion: row.version }, context.signal);
      else {
        attempt.current = createAttempt(draft, attempt.current);
        await api.create(cfg, attempt.current, context.signal);
      }
      if (context.isCurrent() && alive.current) {
        setUncertain(false);
        onDirty(false);
        onSaved();
      }
    } catch (error) {
      if (context.isCurrent() && alive.current) {
        if (error instanceof api.BookkeepingError && [400, 401, 404].includes(error.status)) {
          attempt.current = null;
          setUncertain(false);
        } else if (!row) setUncertain(true);
        setMessage(error instanceof Error ? error.message : "保存失败，内容已保留。");
      }
    } finally {
      if (alive.current) {
        setBusy(false);
        onBusy(false);
      }
    }
  }
  return (
    <form className="book-form" onSubmit={(event) => void save(event)}>
      <h3>{row ? "修改这一笔" : "🐾 记下这一笔"}</h3>
      <fieldset disabled={busy || uncertain}>
        <label>
          收支归属
          <select
            required
            aria-label="本笔收支归属"
            value={draft.scope}
            onChange={(event) => change({ scope: event.target.value as TransactionScope })}
          >
            <option value="" disabled>
              请选择归属
            </option>
            <option value="FAMILY">家庭开销</option>
            <option value="PERSONAL">个人开销</option>
          </select>
        </label>
        <label>
          收支类型
          <select
            value={draft.type}
            onChange={(event) => {
              const type = event.target.value as TransactionType;
              change({ type, categoryId: categories.find((c) => c.type === type)?.id ?? "" });
            }}
          >
            <option value="EXPENSE">支出</option>
            <option value="INCOME">收入</option>
          </select>
        </label>
        <label>
          金额（元）
          <input
            required
            inputMode="decimal"
            value={draft.amount}
            maxLength={11}
            placeholder="例如 28.50"
            onChange={(event) => change({ amount: event.target.value })}
          />
        </label>
        <label>
          分类
          <select
            required
            value={draft.categoryId}
            onChange={(event) => change({ categoryId: event.target.value })}
          >
            {categories
              .filter((c) => c.type === draft.type)
              .map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
          </select>
        </label>
        <label>
          日期
          <input
            required
            type="date"
            min="1000-01-01"
            max="9999-12-31"
            value={draft.occurredOn}
            onChange={(event) => change({ occurredOn: event.target.value })}
          />
        </label>
        <label className="book-remark">
          备注
          <textarea
            maxLength={200}
            value={draft.remark}
            onChange={(event) => change({ remark: event.target.value })}
            placeholder="这一笔的小故事（选填）"
          />
        </label>
      </fieldset>
      {message && (
        <p className="diary-message" role="alert">
          {message}
        </p>
      )}
      {uncertain && (
        <p>
          上次结果未确认，已锁定原内容。可以按原请求重试，或先「刷新核对」流水；不要重复记一笔。
        </p>
      )}
      <div className="book-form-actions">
        <button type="button" disabled={busy} onClick={onCancel}>
          取消
        </button>
        <button className="book-primary" type="submit" disabled={busy}>
          {busy ? "正在保存…" : uncertain ? "按原请求重试" : "保存到云端"}
        </button>
      </div>
    </form>
  );
}
