import { NoPhoneState } from "@page/components/page-state";
import { Input } from "@page/components/ui/input";
import { Label } from "@page/components/ui/label";
import { useLine } from "@page/hooks/use-line";
import { useSendMessage } from "@page/hooks/use-send-message";
import { useSessionQuery } from "@page/hooks/use-session-query";
import { normalizeNumber } from "@page/lib/numbers";
import { Composer } from "@page/modules/messages/composer";
import { useNavigate } from "@tanstack/react-router";
import { MessageSquareText } from "lucide-react";
import { useId, useState } from "react";

export const NewMessage = () => {
  const navigate = useNavigate();
  const id = useId();
  const { data: session } = useSessionQuery();
  const { lines, line, choose } = useLine("sms", session?.phones ?? []);
  const { send } = useSendMessage();
  const [input, setInput] = useState("");
  const number = normalizeNumber(input);
  const invalid = input.trim() !== "" && !number;

  if (session?.phones.length === 0)
    return <NoPhoneState icon={MessageSquareText} />;

  return (
    <main className="flex min-h-0 flex-1 flex-col">
      <div className="mx-auto w-full max-w-2xl flex-1 overflow-y-auto px-5 pt-4">
        <h1 className="text-[28px] font-bold tracking-tight">新短信</h1>
        <div className="mt-5 flex flex-col gap-2">
          <Label htmlFor={id}>号码</Label>
          <Input
            id={id}
            type="tel"
            autoComplete="off"
            autoFocus
            placeholder="对方的手机号"
            value={input}
            aria-invalid={invalid}
            aria-describedby={`${id}-hint`}
            onChange={(event) => setInput(event.target.value)}
          />
          <p
            id={`${id}-hint`}
            className="min-h-5 text-[13px] text-muted-foreground"
          >
            {invalid
              ? "号码里只能有数字、+、* 和 #"
              : line && !line.phone.online
                ? `${line.phone.name} 不在线，现在发不出短信`
                : ""}
          </p>
        </div>
      </div>
      <Composer
        lines={lines}
        line={line}
        onChooseLine={choose}
        ready={Boolean(number && line)}
        onSend={(body) => {
          if (!line) return;
          const phoneId = line.phone.id;
          send({
            phoneId,
            to: number,
            body,
            ...(line.sim ? { simId: line.sim.id } : {}),
          });
          void navigate({
            to: "/chat",
            search: { phone: phoneId, peer: number },
            replace: true,
          });
        }}
      />
    </main>
  );
};
