import { useEffect, useState } from "react";
import { getSyncConfig } from "../../lib/syncEngine";
import { daily } from "./api";
import { formatMoney } from "./model";
import type { DailyStatistics } from "./types";
import "./bookkeeping.css";

/** 日历详情按账号与所选日期读取收支，旧响应不能覆盖新上下文。 */
export default function DailySummary({ date }: { date: string }) {
  const cfg = getSyncConfig();
  const context = JSON.stringify([cfg?.server, cfg?.username, cfg?.token, date]);
  const [revision, setRevision] = useState(0);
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
          <div>
            <span>收入</span>
            <strong>{visible?.data ? "¥ " + formatMoney(visible.data.income) : "读取中…"}</strong>
          </div>
          <div>
            <span>支出</span>
            <strong>{visible?.data ? "¥ " + formatMoney(visible.data.expense) : "读取中…"}</strong>
          </div>
        </div>
      )}
    </section>
  );
}
