import { useState } from "react";
import { money, adjusted, rate, type Stats, type Kind } from "./model";

/** 上周没有分母时不计算百分比涨幅。 */
function Metric({
  label,
  value,
  last,
  cash = false,
  percent = false,
}: {
  label: string;
  value: number | null;
  last: number | null;
  cash?: boolean;
  percent?: boolean;
}) {
  const diff = value === null || last === null ? null : value - last;
  return (
    <div>
      <span>{label}</span>
      <strong>{value === null ? "—" : cash ? money(value) : value + (percent ? "%" : "")}</strong>
      <small>
        {diff === null
          ? "暂无对比"
          : diff === 0
            ? "与上周持平"
            : "比上周" +
              (diff > 0 ? "多" : "少") +
              (cash ? money(Math.abs(diff)) : Math.abs(diff) + (percent ? " 个百分点" : ""))}
      </small>
    </div>
  );
}

/** 七日支出和分类占比图共用临时筛选，原始归属不变。 */
function Finance({ stats }: { stats: Stats }) {
  const [hidden, setHidden] = useState<number[]>([]);
  const { cost, daily, categories } = adjusted(stats, hidden);
  const max = Math.max(1, ...Object.values(daily));
  return (
    <>
      <div className="week-money">
        <h3>支出去向</h3>
        <div className="week-pills">
          {Object.entries(stats.current.归属支出分 ?? {}).map(([key, n]) => (
            <span key={key}>
              {key} <b>{money(n)}</b>
            </span>
          ))}
        </div>
        {stats.largest.length > 0 && (
          <details>
            <summary>大额支出 · 临时排除</summary>
            {stats.largest.map((v, i) => (
              <label key={i}>
                <input
                  type="checkbox"
                  checked={hidden.includes(i)}
                  onChange={(e) =>
                    setHidden(e.target.checked ? [...hidden, i] : hidden.filter((n) => n !== i))
                  }
                />
                排除 {v.day.slice(5)} · {v.remark || v.category} <b>{money(v.cents)}</b>
              </label>
            ))}
          </details>
        )}
        {hidden.length > 0 && (
          <p>
            以下两图已排除 {hidden.length} 笔，分析支出 {money(cost)}
            。上方合计、原始账单和导出内容保持完整。
          </p>
        )}
        <div className="week-charts">
          <section>
            <h4>每日支出 · 元</h4>
            <div className="week-bars">
              {Object.entries(daily).map(([day, n], i) => (
                <div key={day} title={day + " " + money(n)}>
                  <small>{(n / 100).toFixed(2)}</small>
                  <i style={{ height: Math.max(2, (n / max) * 82) }} />
                  <span>{"一二三四五六日"[i]}</span>
                </div>
              ))}
            </div>
          </section>
          <section>
            <h4>分类占比</h4>
            {!cost
              ? "暂无支出"
              : Object.entries(categories)
                  .filter(([, n]) => n > 0)
                  .sort((a, b) => b[1] - a[1])
                  .map(([key, n]) => (
                    <div className="week-category" key={key}>
                      <span>{key}</span>
                      <meter min={0} max={cost} value={n} />
                      <small>
                        {money(n)} · {Math.round((100 * n) / cost)}%
                      </small>
                    </div>
                  ))}
          </section>
        </div>
      </div>
    </>
  );
}

/** 模板只显示本周对应的统计。 */
export function WeeklyStats({ kind, stats }: { kind: Kind; stats: Stats }) {
  const { current: c, previous: p } = stats;
  const noPast =
    kind === "FINANCE"
      ? !p.流水笔数
      : !(p.计划数 || p.记录数 || p.跨周完成 || p.打卡次数 || p.日记篇数 || p.收入分 || p.支出分);
  return (
    <>
      <div className="week-metrics">
        {kind !== "FINANCE" && (
          <>
            <Metric label="计划完成率" value={rate(c)} last={rate(p)} percent />
            {(["计划数", "完成数", "记录数", "跨周完成", "打卡次数", "日记篇数"] as const).map(
              (k) =>
                c[k] !== undefined && (
                  <Metric key={k} label={k} value={c[k]} last={noPast ? null : (p[k] ?? null)} />
                ),
            )}
          </>
        )}
        {kind !== "WORK" &&
          (["收入分", "支出分", "结余分"] as const).map((k) => (
            <Metric
              key={k}
              label={k.slice(0, -1)}
              value={c[k] ?? null}
              last={noPast ? null : (p[k] ?? null)}
              cash
            />
          ))}
      </div>
      {kind === "FINANCE" ? (
        <Finance stats={stats} />
      ) : (
        <>
          {[c.事项, c.下周安排].map((items, i) =>
            items?.length ? (
              <details className="week-events" key={i} open={items.length < 8}>
                <summary>
                  {i ? "下周安排" : "本周足迹"}
                  {items.length === 35 ? " · 最多展示 35 条" : ""}
                </summary>
                {items.map((t, j) => (
                  <p key={j}>{t}</p>
                ))}
              </details>
            ) : null,
          )}
        </>
      )}
    </>
  );
}
