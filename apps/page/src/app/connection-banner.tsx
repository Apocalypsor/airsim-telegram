import { useLiveStatus } from "@page/hooks/use-call";
import { useEffect, useState } from "react";

/** Short interruptions are normal and not worth a message. */
const PATIENCE_MS = 1500;

export const ConnectionBanner = () => {
  const connected = useLiveStatus() === "open";
  const [visible, setVisible] = useState(false);

  useEffect(() => {
    if (connected) return setVisible(false);
    const timer = setTimeout(() => setVisible(true), PATIENCE_MS);
    return () => clearTimeout(timer);
  }, [connected]);

  return (
    <div role="status" className="shrink-0">
      {visible && (
        <p className="bg-muted px-5 py-2 text-center text-sm text-muted-foreground">
          正在重新连接，内容可能不是最新的
        </p>
      )}
    </div>
  );
};
