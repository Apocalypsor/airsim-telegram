import { LinePicker } from "@page/components/line-picker";
import { Button } from "@page/components/ui/button";
import { Textarea } from "@page/components/ui/textarea";
import type { Line } from "@page/lib/lines";
import { ArrowUp } from "lucide-react";
import { useState } from "react";

interface ComposerProps {
  lines: Line[];
  line: Line | undefined;
  onChooseLine: (key: string) => void;
  onSend: (body: string) => void;
  /** False while there is nobody to send it to. */
  ready?: boolean;
}

/** The server refuses anything longer. */
const MAX_LENGTH = 2000;

export const Composer = ({
  lines,
  line,
  onChooseLine,
  onSend,
  ready = true,
}: ComposerProps) => {
  const [body, setBody] = useState("");

  const send = () => {
    if (!ready || !body.trim()) return;
    onSend(body.trim());
    setBody("");
  };

  return (
    <form
      className="shrink-0 border-t bg-background pb-safe-bottom"
      onSubmit={(event) => {
        event.preventDefault();
        send();
      }}
    >
      <div className="mx-auto flex max-w-2xl flex-col gap-2 px-3 py-2">
        <LinePicker
          label="用哪张卡发"
          lines={lines}
          line={line}
          onChoose={onChooseLine}
        />
        <div className="flex items-end gap-2">
          <Textarea
            aria-label="短信内容"
            placeholder="短信"
            rows={1}
            maxLength={MAX_LENGTH}
            value={body}
            onChange={(event) => setBody(event.target.value)}
            onKeyDown={(event) => {
              // With a real keyboard; phones have no modifier for it.
              if (event.key === "Enter" && (event.metaKey || event.ctrlKey))
                send();
            }}
            className="max-h-36 min-h-11 resize-none rounded-[22px] px-4 py-2.5 leading-6"
          />
          <Button
            type="submit"
            size="icon"
            aria-label="发送"
            disabled={!ready || !body.trim()}
            // Keeps the keyboard open between two messages.
            onPointerDown={(event) => event.preventDefault()}
          >
            <ArrowUp strokeWidth={2.4} />
          </Button>
        </div>
      </div>
    </form>
  );
};
