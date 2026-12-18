import { useState, useRef, useEffect } from "react";
import { getSyncConfig } from "../../lib/syncEngine";
import { useConfirmation } from "../../components/useConfirmation";
import {
  names,
  phases,
  request,
  period,
  reportText,
  type Index,
  type Kind,
  type Fields,
  type Report,
} from "./model";
import { WeeklyStats } from "./WeeklyStats";
import "../../components/diary.css";
import "./weekly.css";

const kinds = Object.keys(names) as Kind[];
const sample = {
  LIFE: "完成 6 项生活计划，运动打卡 4 次。周末留了半天给家人。",
  WORK: "本周完成登录联调。导出功能正在测试，下周安排验收。",
  FINANCE: "本周支出 ¥620.00，其中家庭 ¥420.00、个人 ¥200.00。",
};
/** 切换账号时彻底清除旧账户的请求、草稿和历史。 */
export default function WeeklyPanel() {
  const cfg = getSyncConfig();
  return <Center key={JSON.stringify([cfg?.server, cfg?.token, cfg?.username])} cfg={cfg} />;
}
/** 避免把浏览器所在时区误作业务时区。 */
function stamp(time: number) {
  return new Date(time).toLocaleString("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "numeric",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  });
}
/** 共享入口，列表仅加载摘要。 */
function Center({ cfg }: { cfg: ReturnType<typeof getSyncConfig> }) {
  const modal = useRef<HTMLDialogElement>(null);
  const { confirm, confirmation } = useConfirmation();
  const [open, setOpen] = useState(false),
    [index, setIndex] = useState<Index | null>(null);
  const [selected, setSelected] = useState(""),
    [kind, setKind] = useState<Kind>("LIFE");
  const [busy, setBusy] = useState(false),
    [error, setError] = useState(""),
    [tick, setTick] = useState(0);
  const [dirty, setDirty] = useState(false),
    [more, setMore] = useState(false);
  const [generation, setGeneration] = useState(0);
  const server = cfg?.server,
    token = cfg?.token;
  const items = index?.items ?? [];
  const weeks = Array.from(new Set(items.map((r) => r.week)));
  const week = selected || weeks[0];
  const pending = items.some((r) => r.unread);
  useEffect(() => {
    if (!server || !token) return;
    const controller = new AbortController();
    /** 定时只更新周次和未读数。 */
    const load = () =>
      request<Index>({ server, token }, "reports", controller.signal)
        .then((data) => {
          if (controller.signal.aborted) return;
          if (
            !Array.isArray(data.items) ||
            data.items.some(
              (v) =>
                !/^\d{4}-\d{2}-\d{2}$/.test(v.week) ||
                !Number.isFinite(Date.parse(v.week)) ||
                !kinds.includes(v.kind),
            )
          )
            throw new Error();
          setIndex((old) =>
            old && open
              ? {
                  ...data,
                  items: [
                    ...data.items,
                    ...old.items.filter(
                      (o) => data.items.length === 36 && o.week < data.items[35].week,
                    ),
                  ],
                }
              : data,
          );
          setMore(data.items.length === 36);
          setError("");
        })
        .catch(() => {
          if (!controller.signal.aborted) setError("暂时无法获取周报，请检查网络和登录状态。");
        });
    void load();
    const timer = window.setInterval(() => {
      if (!open && document.visibilityState === "visible") void load();
    }, 300000);
    return () => {
      controller.abort();
      window.clearInterval(timer);
    };
  }, [server, token, open, tick]);
  /** 未保存时先在页面内确认，切换模板不会意外丢失文字。 */
  async function leave() {
    if (busy) return false;
    if (dirty && !(await confirm("当前周报有未保存的修改，确定放弃这些修改吗？"))) return false;
    setDirty(false);
    return true;
  }
  /** 关闭时释放当前编辑器。 */
  async function close() {
    if (!(await leave())) return;
    modal.current?.close();
    setOpen(false);
    setSelected("");
  }
  /** 启停使用设置版本，避免旧设备恢复已撤销的许可。 */
  async function toggle() {
    if (!index || !cfg || busy) return;
    const consent =
      "开启后，每周日 21:00 自动生成三份周报，并在周一 00:10 复核。咪记会定期向 DeepSeek 分别发送本人工作与生活计划、记录摘要、打卡次数、日记篇数和收支统计，不含日记正文或账单备注。可随时关闭。确定开启吗？";
    if (
      !(await confirm(
        index.enabled ? "停止以后所有自动周报和待发送的 AI 请求？已保存的报告会保留。" : consent,
      ))
    )
      return;
    setBusy(true);
    setError("");
    try {
      const data = await request<Index>(cfg, "settings", AbortSignal.timeout(15000), "PUT", {
        enabled: !index.enabled,
        version: index.revision,
      });
      setIndex((old) => ({ ...data, items: old?.items ?? data.items }));
      if (!dirty) setGeneration((g) => g + 1);
    } catch (e) {
      setError(e instanceof Error ? e.message : "设置未确认，刷新后再试");
    } finally {
      setBusy(false);
    }
  }
  /** 生成缺失的本周报告，已存在的任务由后台继续处理。 */
  async function generateCurrent() {
    if (!cfg || !index?.enabled || busy || dirty) return;
    setBusy(true);
    setError("");
    try {
      const data = await request<Index>(
        cfg,
        "reports/current",
        AbortSignal.timeout(15000),
        "POST",
        { version: index.revision },
      );
      setIndex(data);
      setMore(data.items.length === 36);
      setSelected(data.items[0]?.week ?? "");
      setGeneration((g) => g + 1);
      setTick((t) => t + 1);
    } catch (e) {
      setError(e instanceof Error ? e.message : "提交结果未确认，请刷新周报。");
    } finally {
      setBusy(false);
    }
  }
  /** 保留已载入周次，翻页不改变编辑中的报告。 */
  async function earlier() {
    if (!cfg || !index) return;
    setBusy(true);
    try {
      const data = await request<Index>(
        cfg,
        "reports?before=" + weeks.at(-1),
        AbortSignal.timeout(15000),
      );
      setMore(data.items.length === 36);
      setIndex({ ...data, items: [...items, ...data.items] });
    } catch {
      setError("没有加载到更早的周报，请重试。");
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      {confirmation}
      <button
        className="timeline-entry week-entry"
        onClick={() => {
          setOpen(true);
          modal.current?.showModal();
        }}
      >
        <span>▤ 周报{pending && <i aria-label="有未读周报" />}</span>
      </button>
      <dialog
        ref={modal}
        className="diary-dialog week-dialog"
        aria-labelledby="weekly-title"
        onCancel={(e) => {
          e.preventDefault();
          void close();
        }}
      >
        {open && (
          <>
            <header className="timeline-heading">
              <div>
                <small>咪记 · 每周回顾</small>
                <h2 id="weekly-title">一周的足迹</h2>
              </div>
              <button aria-label="关闭周报" onClick={close}>
                ×
              </button>
            </header>
            <div className="week-consent">
              <div>
                <b>{index?.enabled ? "已开启自动周报" : "每周日 21:00 · 三份 AI 周报"}</b>
                <small>
                  {!cfg
                    ? "登录并同步后即可开启"
                    : index?.enabled && index.nextDue
                      ? "下次处理 " + stamp(index.nextDue) + "（北京时间）"
                      : "生活、工作、财务分别总结，周一凌晨复核"}
                </small>
              </div>
              <div className="week-buttons">
                {index?.enabled && index.currentWeek && !weeks.includes(index.currentWeek) && (
                  <button
                    className="diary-primary"
                    disabled={busy || dirty}
                    onClick={generateCurrent}
                  >
                    {dirty ? "保存修改后可生成本周周报" : "立即生成本周周报"}
                  </button>
                )}
                {index && (
                  <button
                    className={index.enabled ? "" : "diary-primary"}
                    disabled={busy}
                    onClick={toggle}
                  >
                    {index.enabled ? "关闭自动生成" : "了解并开启"}
                  </button>
                )}
              </div>
            </div>
            {error && (
              <p role="alert">
                {error} <button onClick={() => setTick((t) => t + 1)}>重试</button>
              </p>
            )}
            <div className="week-nav">
              {kinds.map((k) => (
                <button
                  key={k}
                  disabled={busy}
                  aria-pressed={kind === k}
                  onClick={async () => {
                    if (kind !== k && (await leave())) setKind(k);
                  }}
                >
                  {names[k]}
                  {items.some((r) => r.kind === k && r.week === week && r.unread) && (
                    <i aria-label="未读" />
                  )}
                </button>
              ))}
              {week && (
                <select
                  aria-label="历史周次"
                  disabled={busy}
                  value={week}
                  onChange={async (e) => {
                    const v = e.target.value;
                    if (await leave()) setSelected(v);
                  }}
                >
                  {weeks.map((w) => (
                    <option key={w} value={w}>
                      {period(w)}
                      {items.some((r) => r.week === w && r.unread) ? " · 未读" : ""}
                    </option>
                  ))}
                </select>
              )}
              {more && (
                <button disabled={busy} onClick={earlier}>
                  更早
                </button>
              )}
            </div>
            {week && cfg ? (
              <Editor
                key={week + kind + generation}
                cfg={cfg}
                enabled={!!index?.enabled}
                week={week}
                kind={kind}
                onDirty={setDirty}
                setBusy={setBusy}
                seen={() =>
                  setIndex(
                    (old) =>
                      old && {
                        ...old,
                        items: old.items.map((r) =>
                          r.week === week && r.kind === kind ? { ...r, unread: false } : r,
                        ),
                      },
                  )
                }
              />
            ) : (
              <div className="week-sample">
                <small>示例 · {names[kind]}周报</small>
                <p>{sample[kind]}</p>
                {index?.enabled
                  ? "第一份周报生成后会出现在这里。"
                  : "开启后将根据已同步的内容自动整理。"}
              </div>
            )}
          </>
        )}
      </dialog>
    </>
  );
}
/** 保留本地草稿，冲突时把云端新版本放在旁边供对照。 */
function Editor({
  cfg,
  week,
  kind,
  enabled,
  onDirty,
  setBusy,
  seen,
}: {
  cfg: NonNullable<ReturnType<typeof getSyncConfig>>;
  week: string;
  kind: Kind;
  enabled: boolean; /** 标记未保存输入，切换前提示。 */
  onDirty: (d: boolean) => void;
  /** 防止保存时切换。 */
  setBusy: (v: boolean) => void;
  /** 只清除当前模板的未读标记。 */
  seen: () => void;
}) {
  const [row, setRow] = useState<Report | null>(null),
    [form, setForm] = useState<Fields>({ draft: "", reflection: "", goal: "" });
  const [notice, setNotice] = useState(""),
    [reload, setReload] = useState(0),
    [saving, setSaving] = useState(false),
    [stats, setStats] = useState(true);
  const [conflict, setConflict] = useState<Report | null>(null);
  const dirty = useRef(false);
  const path = "reports/" + week + "/" + kind;
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let timer = 0;
    /** 只轮询正在处理的报告，编辑期间保留输入。 */
    async function load() {
      try {
        const value = await request<Report>(cfg, path, signal);
        if (signal.aborted || dirty.current) return;
        if (value.week !== week || value.kind !== kind || !Object.hasOwn(phases, value.phase))
          throw new Error("周报数据不完整");
        setRow(value);
        setForm({
          draft: value.draft ?? value.aiText ?? "",
          reflection: value.reflection ?? "",
          goal: value.goal ?? "",
        });
        if (value.unread)
          void request<boolean>(cfg, path + "/seen", signal, "POST", { version: value.version })
            .then((done) => {
              if (!signal.aborted && done) seen();
            })
            .catch(() => {});
        else seen();
        if (["QUEUED", "GENERATING", "AI_RETRY"].includes(value.phase))
          timer = window.setTimeout(load, 5000);
      } catch (e) {
        if (!signal.aborted) setNotice(e instanceof Error ? e.message : "获取周报失败");
      }
    }
    void load();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [path, reload]);
  /** 改动时停止自动覆盖表单。 */
  function update(fields: Partial<Fields>) {
    dirty.current = true;
    onDirty(true);
    setForm((old) => ({ ...old, ...fields }));
    setNotice("");
  }
  /** 写入使用报告版本，冲突后保留输入并取得对照稿。 */
  async function write(refresh: boolean) {
    if (!row || saving) return;
    setSaving(true);
    setBusy(true);
    setNotice("");
    try {
      if (refresh) {
        await request(cfg, path + "/refresh", AbortSignal.timeout(15000), "POST", {});
        setReload((n) => n + 1);
        setNotice("已加入重新统计队列。");
      } else {
        const result = await request<Report>(cfg, path, AbortSignal.timeout(15000), "PUT", {
          version: row.version,
          ...form,
        });
        setRow(result);
        setConflict(null);
        dirty.current = false;
        onDirty(false);
        setNotice("周报已保存");
        setReload((n) => n + 1);
      }
    } catch (e) {
      setNotice(e instanceof Error ? e.message : "操作未确认，请核对后再试");
      if (!refresh)
        try {
          const latest = await request<Report>(cfg, path, AbortSignal.timeout(15000));
          if (latest.version !== row.version) setConflict(latest);
        } catch {
          /* 保留本地输入 */
        }
    } finally {
      setBusy(false);
      setSaving(false);
    }
  }
  /** 仅导出当前可见模板和所选统计。 */
  async function share(download: boolean) {
    if (!row) return;
    const content = reportText(row, form, stats);
    try {
      if (download) {
        const a = document.createElement("a");
        a.href = URL.createObjectURL(new Blob([content], { type: "text/plain;charset=utf-8" }));
        a.download = names[kind] + "周报-" + week + ".txt";
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
      } else await navigator.clipboard.writeText(content);
      setNotice(download ? "已导出文本" : "已复制周报");
    } catch {
      setNotice("操作失败，可以选中正文手动复制。");
    }
  }
  return (
    <>
      {notice && <p role="status">{notice}</p>}
      {!row ? (
        <p>
          {notice ? (
            <button
              onClick={() => {
                setNotice("");
                setReload((n) => n + 1);
              }}
            >
              重试
            </button>
          ) : (
            "正在读取周报…"
          )}
        </p>
      ) : (
        <>
          <div className="week-meta">
            <span>
              {phases[row.phase]}
              {row.cutoff ? " · 数据截至 " + stamp(row.cutoff) : ""}
              {row.cutoff && row.cutoff < Date.parse(week + "T00:00:00+08:00") + 7 * 86400000
                ? " · 周日初稿"
                : ""}
              {row.generatedAt ? " · 生成于 " + stamp(row.generatedAt) : ""}
            </span>
            <button
              disabled={
                !enabled || saving || dirty.current || ["GENERATING", "QUEUED"].includes(row.phase)
              }
              onClick={() => write(true)}
            >
              重新统计
            </button>
          </div>
          {row.stats && <WeeklyStats key={row.cutoff} kind={kind} stats={row.stats} />}
          {row.phase !== "READY" && row.aiText && (
            <p>下方保留上次生成的内容，可能与最新数据不同。</p>
          )}
          <section className="week-editor">
            {row.aiText && form.draft !== row.aiText && (
              <details>
                <summary>对比 AI 原稿</summary>
                <p>{row.aiText}</p>
                <button disabled={saving} onClick={() => update({ draft: row.aiText ?? "" })}>
                  采用 AI 原稿
                </button>
              </details>
            )}
            {conflict && (
              <div className="week-conflict">
                <b>云端已有新版本，本地修改仍保留。</b>
                <p>
                  {[conflict.draft ?? conflict.aiText, conflict.reflection, conflict.goal].join(
                    "\n",
                  )}
                </p>
                <button
                  onClick={() => {
                    setRow(conflict);
                    setConflict(null);
                    setNotice("请核对修改后再次保存。");
                  }}
                >
                  已对比，继续编辑本地稿
                </button>
              </div>
            )}
            {(["draft", "reflection", "goal"] as const).map((key, i) => (
              <label key={key}>
                {["周报正文", "本周复盘", "下周目标"][i]}
                <textarea
                  rows={i === 0 ? 6 : 2}
                  disabled={saving}
                  value={form[key]}
                  maxLength={i === 0 ? 6000 : 2000}
                  placeholder={["记录这一周的收获…", "最想记住的一件事…", "下一步想做什么？"][i]}
                  onChange={(e) => update({ [key]: e.target.value })}
                />
              </label>
            ))}
          </section>
          <footer>
            <label>
              <input type="checkbox" checked={stats} onChange={(e) => setStats(e.target.checked)} />
              附上统计
            </label>
            <button onClick={() => share(false)}>复制</button>
            <button onClick={() => share(true)}>导出文本</button>
            <button
              disabled={saving || !!conflict || !dirty.current}
              className="diary-primary"
              onClick={() => write(false)}
            >
              保存周报
            </button>
          </footer>
        </>
      )}
    </>
  );
}
