import { AuthGate } from "@page/app/auth-gate";
import { FullPageNotice } from "@page/app/full-page-notice";
import { router } from "@page/app/router";
import { startServices } from "@page/app/services";
import { Toaster } from "@page/components/ui/sonner";
import { queryClient } from "@page/lib/query-client";
import { followTheme, telegram } from "@page/lib/telegram";
import { followViewport } from "@page/lib/viewport";
import { QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import "@page/styles/app.css";

/** Clear of Telegram's own buttons, which float over a full-screen page. */
const TOAST_OFFSET = { top: "calc(var(--safe-top) + 1rem)" };

const App = () => {
  if (!telegram.loaded)
    return (
      <FullPageNotice
        title="没能连上 Telegram"
        description="打开这个页面需要从 telegram.org 加载一个文件，这次没有成功。请检查网络后再试。"
        action={{ label: "重新加载", run: () => window.location.reload() }}
      />
    );

  if (!telegram.initData)
    return (
      <FullPageNotice
        title="请从 Telegram 打开"
        description="这个页面只能在 Telegram 里使用。打开你的机器人，点聊天框旁边的“面板”。"
      />
    );

  return (
    <QueryClientProvider client={queryClient}>
      <AuthGate>
        <RouterProvider router={router} />
      </AuthGate>
      <Toaster
        position="top-center"
        duration={2500}
        offset={TOAST_OFFSET}
        mobileOffset={TOAST_OFFSET}
      />
    </QueryClientProvider>
  );
};

followTheme();
followViewport();
telegram.start();
if (telegram.initData) startServices();

const root = document.getElementById("root");
if (root) createRoot(root).render(<App />);
