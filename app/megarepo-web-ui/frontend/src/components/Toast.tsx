import { createContext, useContext, useState, useCallback, type ReactNode } from 'react';

type ToastType = 'success' | 'error' | 'info' | 'warning';

interface Toast {
  id: number;
  type: ToastType;
  message: string;
}

interface ToastContextValue {
  showToast: (type: ToastType, message: string) => void;
}

const ToastContext = createContext<ToastContextValue | null>(null);

let nextId = 0;

/** Long enough to read, and longer for a problem: it says what to do about it. */
function visibleFor(type: ToastType, message: string): number {
  const reading = 3000 + message.length * 50;
  return type === 'success' || type === 'info' ? reading : Math.max(8000, reading * 1.5);
}

const iconMap: Record<ToastType, string> = {
  success: '\u2713',
  error: '\u2717',
  info: '\u24D8',
  warning: '\u26A0',
};

const borderColorMap: Record<ToastType, string> = {
  success: 'border-l-green-500',
  error: 'border-l-red-500',
  info: 'border-l-blue-500',
  warning: 'border-l-amber-500',
};

const iconColorMap: Record<ToastType, string> = {
  success: 'text-green-700',
  error: 'text-red-600',
  info: 'text-blue-600',
  warning: 'text-amber-700',
};

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);

  const showToast = useCallback((type: ToastType, message: string) => {
    const id = nextId++;
    setToasts((prev) => [...prev, { id, type, message }]);
    setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id));
    }, visibleFor(type, message));
  }, []);

  const dismiss = useCallback((id: number) => {
    setToasts((prev) => prev.filter((t) => t.id !== id));
  }, []);

  return (
    <ToastContext.Provider value={{ showToast }}>
      {children}
      <div className="fixed bottom-4 right-4 z-[2000] flex w-[380px] max-w-[calc(100vw-2rem)] flex-col gap-2">
        {toasts.map((toast) => (
          <div
            key={toast.id}
            role={toast.type === 'error' || toast.type === 'warning' ? 'alert' : 'status'}
            className={`flex items-center gap-2.5 px-4 py-3 rounded-lg bg-white border border-slate-200 shadow-lg animate-[toastSlideIn_0.25s_ease] text-sm border-l-4 ${borderColorMap[toast.type]}`}
          >
            <span aria-hidden="true" className={`text-base shrink-0 ${iconColorMap[toast.type]}`}>
              {iconMap[toast.type]}
            </span>
            <span className="min-w-0 flex-1 break-words text-slate-800">{toast.message}</span>
            <button
              type="button"
              aria-label="Dismiss message"
              className="bg-transparent border-none text-slate-500 text-lg cursor-pointer px-1 leading-none hover:text-slate-800"
              onClick={() => dismiss(toast.id)}
            >
              {'\u00D7'}
            </button>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}

export function useToast(): ToastContextValue {
  const ctx = useContext(ToastContext);
  if (!ctx) {
    throw new Error('useToast must be used within ToastProvider');
  }
  return ctx;
}
