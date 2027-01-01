import type { ReactNode } from "react";

interface ScreenProps {
  title: string;
  actions?: ReactNode;
  children: ReactNode;
}

/** A tab: large title, optional actions, and one scrolling area. */
export const Screen = ({ title, actions, children }: ScreenProps) => (
  <main className="flex min-h-0 flex-1 flex-col">
    <header className="mx-auto flex h-16 w-full max-w-2xl shrink-0 items-center justify-between pr-3 pl-5">
      <h1 className="text-[28px] font-bold tracking-tight">{title}</h1>
      {actions}
    </header>
    <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain">
      <div className="mx-auto flex min-h-full w-full max-w-2xl flex-col">
        {children}
      </div>
    </div>
  </main>
);
