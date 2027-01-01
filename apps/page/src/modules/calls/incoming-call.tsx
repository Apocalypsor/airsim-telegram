import { calls } from "@page/app/services";
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetTitle,
} from "@page/components/ui/sheet";
import { usePhones } from "@page/hooks/use-session-query";
import { lineHint } from "@page/lib/lines";
import { callerName } from "@page/modules/calls/describe";
import { RoundButton } from "@page/modules/calls/round-button";
import { useRinging } from "@page/modules/calls/use-ringing";
import type { Call } from "@server/types";
import { useNavigate } from "@tanstack/react-router";
import { Phone } from "lucide-react";

interface IncomingCallProps {
  call: Call;
  /** Lets it ring without the sheet. */
  onIgnore: () => void;
}

export const IncomingCall = ({ call, onIgnore }: IncomingCallProps) => {
  const navigate = useNavigate();
  const phones = usePhones();
  useRinging(true);

  return (
    <Sheet open onOpenChange={(open) => !open && onIgnore()}>
      <SheetContent
        side="bottom"
        className="mx-auto max-w-md items-center gap-1 rounded-t-3xl px-5 pt-8 pb-[calc(var(--safe-bottom)+1.5rem)] text-center"
      >
        <SheetDescription className="text-[15px]">
          {["来电", lineHint(phones, call.phoneId, call.sim)]
            .filter(Boolean)
            .join(" · ")}
        </SheetDescription>
        <SheetTitle className="max-w-full truncate text-[28px] font-semibold tracking-tight">
          {callerName(call)}
        </SheetTitle>
        {call.name && (
          <p className="text-base text-muted-foreground tabular-nums">
            {call.number}
          </p>
        )}
        <div className="mt-7 flex w-full max-w-72 justify-between">
          <RoundButton
            tone="end"
            icon={Phone}
            label="拒接"
            onClick={() => calls.hangUp(call.id)}
          />
          <RoundButton
            tone="answer"
            icon={Phone}
            label="接听"
            onClick={() => {
              calls.answer(call.id);
              if (calls.getState().id !== call.id) return;
              void navigate({ to: "/call/$id", params: { id: call.id } });
            }}
          />
        </div>
      </SheetContent>
    </Sheet>
  );
};
