import { calls } from "@page/app/services";
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetTitle,
} from "@page/components/ui/sheet";
import { callerName } from "@page/modules/calls/describe";
import { RoundButton } from "@page/modules/calls/round-button";
import { useRinging } from "@page/modules/calls/use-ringing";
import type { Call } from "@server/types";
import { useNavigate } from "@tanstack/react-router";
import { Phone } from "lucide-react";

/** Somebody is on the line although answering had seemed to fail. */
export const WaitingCall = ({
  call,
  onIgnore,
}: {
  call: Call;
  onIgnore: () => void;
}) => {
  const navigate = useNavigate();
  useRinging(true);

  return (
    <Sheet open onOpenChange={(open) => !open && onIgnore()}>
      <SheetContent
        side="bottom"
        // Too important to disappear with a tap next to it.
        onInteractOutside={(event) => event.preventDefault()}
        className="mx-auto max-w-md items-center gap-1 rounded-t-3xl px-5 pt-8 pb-[calc(var(--safe-bottom)+1.5rem)] text-center"
      >
        <SheetTitle className="max-w-full truncate text-[28px] font-semibold tracking-tight">
          {callerName(call)}
        </SheetTitle>
        <SheetDescription className="max-w-xs text-[15px] text-balance">
          电话接通了，对方正在等。请点“回到通话”，不然 20 秒内会自动挂断
        </SheetDescription>
        <div className="mt-7 flex w-full max-w-72 justify-between">
          <RoundButton
            tone="end"
            icon={Phone}
            label="挂断"
            onClick={() => calls.hangUp(call.id)}
          />
          <RoundButton
            tone="answer"
            icon={Phone}
            label="回到通话"
            onClick={() => {
              calls.join(call.id);
              if (calls.getState().id !== call.id) return;
              void navigate({ to: "/call/$id", params: { id: call.id } });
            }}
          />
        </div>
      </SheetContent>
    </Sheet>
  );
};
