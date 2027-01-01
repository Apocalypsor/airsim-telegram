import { calls } from "@page/app/services";
import { telegram } from "@page/lib/telegram";
import type { DialRequest } from "@page/modules/calls/call-controller";
import { useLocation, useNavigate } from "@tanstack/react-router";
import { toast } from "sonner";

/** Dials and opens the call screen. Has to be called directly from a tap. */
export const useStartCall = () => {
  const navigate = useNavigate();
  const { pathname } = useLocation();

  return async (request: DialRequest) => {
    const id = calls.dial(request);
    if (!id) return toast.error("已经在通话中");
    telegram.feedback("tap");
    // The screen returns here after the call. With the number still filled in,
    // a late tap on 挂断 would hit 拨号 and call again.
    if (pathname === "/calls")
      await navigate({
        to: "/calls",
        search: { view: "dial" },
        replace: true,
      });
    void navigate({ to: "/call/$id", params: { id } });
  };
};
