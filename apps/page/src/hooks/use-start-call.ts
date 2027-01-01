import { calls } from "@page/app/services";
import { telegram } from "@page/lib/telegram";
import type { DialRequest } from "@page/modules/calls/call-controller";
import { useNavigate } from "@tanstack/react-router";
import { toast } from "sonner";

/** Dials and opens the call screen. Has to be called directly from a tap. */
export const useStartCall = () => {
  const navigate = useNavigate();

  return (request: DialRequest) => {
    const id = calls.dial(request);
    if (!id) return toast.error("已经在通话中");
    telegram.feedback("tap");
    void navigate({ to: "/call/$id", params: { id } });
  };
};
