import { useEffect, useRef, useState } from "react";
import { getSyncConfig } from "../../lib/syncEngine";
import { daily, dailyDetails } from "./api";
import { formatMoney, scopeLabel } from "./model";
import type { BookkeepingConfig, DailyStatistics, TransactionType } from "./types";
import "./bookkeeping.css";

/** 日历详情按账号与所选日期读取收支，旧响应不能覆盖新上下文。 */
export default function DailySummary({ date }: { date: string }) {
  const cfg = getSyncConfig();
  const context = JSON.stringify([cfg?.server, cfg?.username, cfg?.token, date]);
  const [revision, setRevision] = useState(0);
  const [detail, setDetail] = useState<TransactionType | null>(null);
  const [state, setState] = useState<{ context: string; data?: DailyStatistics; error?: string }>({
    context: "",
  });
  useEffect(() => {
    /** 成功入账后重新查询，也覆盖跨日修改和删除。 */
    const refresh = () => setRevision((value) => value + 1);
    window.addEventListener("bookkeeping:changed", refresh);
    return () => window.removeEventListener("bookkeeping:changed", refresh);
  }, []);
  useEffect(() => {
    const controller = new AbortController();
    setDetail(null);
    let current = true;
    setState({ context });
    if (cfg)
      void daily(cfg, date, controller.signal)
        .then((data) => {
          if (current) setState({ context, data });
        })
        .catch((error) => {
          if (current)
            setState({
              context,
              error: error instanceof Error ? error.message : "当天收支读取失败",
            });
        });
    return () => {
      current = false;
      controller.abort();
    };
  }, [context, revision]);
  const visible = state.context === context ? state : undefined;
  return (
    <section className="daily-finance" aria-label="当日收支">
      <div className="daily-finance-heading">
        <h3 className="section-title">当日收支</h3>
        {cfg && (
          <button
            className="link-btn"
            onClick={() => setRevision((value) => value + 1)}
            aria-label="刷新当日收支"
          >
            ↻ 刷新
          </button>
        )}
      </div>
      {!cfg ? (
        <p className="daily-finance-note">登录后查看你的当日收入和支出。</p>
      ) : visible?.error ? (
        <p className="daily-finance-note" role="alert">
          {visible.error}
        </p>
      ) : (
        <div className="daily-finance-values" aria-busy={!visible?.data}>
          {(["INCOME", "EXPENSE"] as const).map((type) => {
            const label = type === "INCOME" ? "收入" : "支出";
            const amount = type === "INCOME" ? visible?.data?.income : visible?.data?.expense;
            return (
              <button
                key={type}
                type="button"
                disabled={!amount}
                aria-haspopup="dialog"
                title={"查看当日" + label + "明细"}
                onClick={() => setDetail(type)}
              >
                <span>
                  {label}
                  <i aria-hidden="true">›</i>
                </span>
                <strong>{amount ? "¥ " + formatMoney(amount) : "读取中…"}</strong>
              </button>
            );
          })}
        </div>
      )}
      {cfg && visible?.data && detail && (
        <DailyDetails cfg={cfg} date={date} type={detail} close={() => setDetail(null)} />
      )}
    </section>
  );
}

/** 只读展示选中日的同类流水，关闭时取消未完成的请求。 */
function DailyDetails({
  cfg,
  date,
  type,
  close,
}: {
  cfg: BookkeepingConfig;
  date: string;
  type: TransactionType;
  /** 返回日历并保留选中日期。 */
  close: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [rows, setRows] = useState<Awaited<ReturnType<typeof dailyDetails>>>();
  const [failed, setFailed] = useState(false);
  const [attempt, retry] = useState(0);
  const income = type === "INCOME";
  const label = income ? "收入" : "支出";
  useEffect(() => {
    const el = dialog.current!;
    el.showModal();
    return () => el.close();
  }, []);
  const { server, token } = cfg;
  useEffect(() => {
    const controller = new AbortController();
    setFailed(false);
    void dailyDetails({ server, token }, date, type, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setRows(data);
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => controller.abort();
  }, [server, token, date, type, attempt]);
  const cents =
    rows?.reduce((sum, row) => sum + BigInt(row.amount.replace(".", "")), BigInt(0)) ?? BigInt(0);
  const digits = String(cents).padStart(3, "0");
  const total = formatMoney(digits.slice(0, -2) + "." + digits.slice(-2));
  return (
    <dialog
      ref={dialog}
      className="diary-dialog daily-details"
      aria-labelledby="daily-detail-title"
      onCancel={close}
      onClick={(event) => {
        if (event.target !== event.currentTarget) return;
        const rect = event.currentTarget.getBoundingClientRect();
        if (
          event.clientX < rect.left ||
          event.clientX > rect.right ||
          event.clientY < rect.top ||
          event.clientY > rect.bottom
        )
          close();
      }}
    >
      <header className="timeline-heading">
        <div>
          <small>{date}</small>
          <h2 id="daily-detail-title">{label}明细</h2>
        </div>
        <button type="button" aria-label="关闭明细" onClick={close}>
          ×
        </button>
      </header>
      {failed ? (
        <p role="alert">
          未能读取明细。{" "}
          <button type="button" onClick={() => retry((n) => n + 1)}>
            重试
          </button>
        </p>
      ) : !rows ? (
        <p role="status">正在读取明细…</p>
      ) : !rows.length ? (
        <p>这一天还没有{label}记录。</p>
      ) : (
        <>
          <div className="daily-detail-total">
            <span>
              共 {rows.length} 笔{label}
            </span>
            <strong>¥ {total}</strong>
          </div>
          {rows.map((row) => (
            <article className="book-row" key={row.id}>
              <div>
                <b>{row.category}</b>{" "}
                <span className={"book-scope book-scope-" + (row.scope ?? "pending")}>
                  {scopeLabel(row.scope)}
                </span>
                {row.remark && <p>{row.remark}</p>}
              </div>
              <strong className={income ? "book-income" : "book-expense"}>
                {income ? "+" : "−"} ¥{formatMoney(row.amount)}
              </strong>
            </article>
          ))}
        </>
      )}
    </dialog>
  );
}
