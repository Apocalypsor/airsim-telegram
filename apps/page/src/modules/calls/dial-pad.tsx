import { LinePicker } from "@page/components/line-picker";
import { Button } from "@page/components/ui/button";
import { useArmed } from "@page/hooks/use-armed";
import { useLine } from "@page/hooks/use-line";
import { useStartCall } from "@page/hooks/use-start-call";
import { callThrough } from "@page/lib/lines";
import { dialableCharacters, normalizeNumber } from "@page/lib/numbers";
import { telegram } from "@page/lib/telegram";
import { Keypad } from "@page/modules/calls/keypad";
import type { Phone } from "@server/types";
import { cn } from "cn";
import { ClipboardPaste, Delete, Phone as PhoneIcon } from "lucide-react";
import { useRef, useState } from "react";
import { toast } from "sonner";

interface DialPadProps {
  phones: Phone[];
  /** Where the number came from; empty to use the last choice. */
  phoneId: string;
  sim: string;
  initialNumber: string;
}

const MAX_LENGTH = 40;

export const DialPad = ({
  phones,
  phoneId,
  sim,
  initialNumber,
}: DialPadProps) => {
  const armed = useArmed();
  const startCall = useStartCall();
  const input = useRef<HTMLInputElement>(null);
  const [value, setValue] = useState(dialableCharacters(initialNumber));
  const { lines, line, choose } = useLine("voice", phones, { phoneId, sim });
  const number = normalizeNumber(value);

  /** Types at the cursor, like the keyboard this pad replaces. */
  const insert = (text: string) => {
    const field = input.current;
    const start = field?.selectionStart ?? value.length;
    const end = field?.selectionEnd ?? value.length;
    change(
      value.slice(0, start) + text + value.slice(end),
      start + text.length,
    );
  };

  const erase = () => {
    const field = input.current;
    const end = field?.selectionEnd ?? value.length;
    const start = field?.selectionStart ?? end;
    const from = start === end ? Math.max(0, start - 1) : start;
    telegram.feedback("tap");
    change(value.slice(0, from) + value.slice(end), from);
  };

  const change = (next: string, cursor: number) => {
    setValue(next.slice(0, MAX_LENGTH));
    requestAnimationFrame(() =>
      input.current?.setSelectionRange(cursor, cursor),
    );
  };

  const paste = async () => {
    const text = await navigator.clipboard.readText().catch(() => null);
    if (text === null) return toast.error("没能读取剪贴板，请长按号码栏粘贴");
    const pasted = dialableCharacters(text);
    if (!pasted) return toast.error("剪贴板里没有号码");
    change(pasted, pasted.length);
  };

  return (
    <div className="flex flex-1 flex-col items-center justify-end px-5 pb-5 short:pb-2">
      <div className="flex w-full max-w-80 flex-1 flex-col items-center justify-center py-2 short:py-0">
        <input
          ref={input}
          aria-label="号码"
          // Keeps the system keyboard away; typing and pasting still work.
          inputMode="none"
          autoComplete="off"
          placeholder="输入号码"
          maxLength={MAX_LENGTH}
          value={value}
          onChange={(event) => setValue(dialableCharacters(event.target.value))}
          className={cn(
            "h-12 w-full bg-transparent text-center font-normal tabular-nums outline-none placeholder:text-xl placeholder:text-muted-foreground",
            value.length > 20
              ? "text-base"
              : value.length > 14
                ? "text-2xl"
                : "text-[32px]",
          )}
        />
        <LinePicker
          className="mt-2 w-full short:mt-0"
          label="用哪张卡打"
          lines={lines}
          line={line}
          onChoose={choose}
        />
        <p className="min-h-5 pt-1 text-center text-[13px] text-muted-foreground">
          {line &&
            !line.phone.online &&
            `${line.phone.name} 不在线，现在打不出去`}
        </p>
      </div>

      <Keypad onPress={insert} onHoldZero={() => insert("+")} />

      <div className="mt-3 short:mt-2 grid grid-cols-3 items-center justify-items-center gap-x-6">
        <div className="grid size-18 short:size-14 place-items-center">
          {"clipboard" in navigator && (
            <Button
              variant="ghost"
              size="icon"
              aria-label="粘贴"
              className="size-12 text-muted-foreground"
              onClick={paste}
            >
              <ClipboardPaste />
            </Button>
          )}
        </div>
        <Button
          aria-label="拨号"
          disabled={!number || !line}
          className="size-18 short:size-14 rounded-full bg-success text-success-foreground hover:bg-success/85"
          aria-disabled={!armed}
          onClick={() => armed && line && startCall(callThrough(line, number))}
        >
          <PhoneIcon className="size-7 fill-current" strokeWidth={0} />
        </Button>
        <div className="grid size-18 short:size-14 place-items-center">
          {value && (
            <Button
              variant="ghost"
              size="icon"
              aria-label="删除"
              className="size-12 text-muted-foreground"
              onClick={erase}
            >
              <Delete />
            </Button>
          )}
        </div>
      </div>
    </div>
  );
};
