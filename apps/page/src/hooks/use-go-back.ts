import { useCanGoBack, useRouter } from "@tanstack/react-router";
import { useCallback } from "react";

/** Returns to where the user came from, or up when a chat link led here. */
export const useGoBack = () => {
  const router = useRouter();
  const canGoBack = useCanGoBack();

  return useCallback(() => {
    if (canGoBack) return router.history.back();

    const { pathname } = router.state.location;
    const to = pathname.startsWith("/call/")
      ? "/calls"
      : pathname === "/phones"
        ? "/phones"
        : "/messages";
    void router.navigate({ to, replace: true });
  }, [router, canGoBack]);
};
