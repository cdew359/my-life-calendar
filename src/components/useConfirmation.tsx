import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import "./confirmation.css";

type Question = {
  message: string;
  /** 把用户的明确选择交还发起操作，取消或卸载时返回 false。 */
  resolve: (accepted: boolean) => void;
  focus: HTMLElement | null;
};
export type ConfirmAction = (message: string) => Promise<boolean>;

/** 页面内确认替代系统弹窗，关闭后恢复输入焦点；组件卸载视为取消。 */
export function useConfirmation() {
  const dialog = useRef<HTMLDialogElement>(null);
  const pending = useRef<Question | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  /** 先完成当前确认，再关闭弹窗并把焦点交还原控件。 */
  const settle = useCallback((accepted: boolean) => {
    const question = pending.current;
    if (!question) return;
    pending.current = null;
    dialog.current?.close();
    setMessage(null);
    question.resolve(accepted);
    if (question.focus?.isConnected) question.focus.focus({ preventScroll: true });
  }, []);
  /** 请求页面内确认，同时记录返回焦点和待完成的选择。 */
  const confirm = useCallback<ConfirmAction>((text) => {
    pending.current?.resolve(false);
    return new Promise<boolean>((resolve) => {
      pending.current = {
        message: text,
        resolve,
        focus: document.activeElement instanceof HTMLElement ? document.activeElement : null,
      };
      setMessage(text);
    });
  }, []);
  useEffect(() => {
    if (message !== null && !dialog.current?.open) dialog.current?.showModal();
  }, [message]);
  useEffect(
    () => () => {
      pending.current?.resolve(false);
      pending.current = null;
    },
    [],
  );
  const confirmation = createPortal(
    <dialog
      ref={dialog}
      className="confirm-dialog"
      aria-label="请确认这个操作"
      onCancel={(event) => {
        event.preventDefault();
        event.stopPropagation();
        settle(false);
      }}
    >
      <span className="confirm-cat" aria-hidden="true">
        🐱
      </span>
      <h2>再确认一下喵</h2>
      <p>{message}</p>
      <div className="confirm-actions">
        <button autoFocus onClick={() => settle(false)}>
          取消，留在这里
        </button>
        <button className="confirm-accept" onClick={() => settle(true)}>
          确定继续
        </button>
      </div>
    </dialog>,
    document.body,
  );
  return { confirm, confirmation };
}
