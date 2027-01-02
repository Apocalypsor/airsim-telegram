import { ErrorState } from "@page/components/page-state";
import { Button } from "@page/components/ui/button";
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetHeader,
  SheetTitle,
} from "@page/components/ui/sheet";
import { Skeleton } from "@page/components/ui/skeleton";
import { useNow } from "@page/hooks/use-now";
import { api, unwrap } from "@page/lib/api";
import { copyText } from "@page/lib/clipboard";
import { formatTimer } from "@page/lib/format";
import { telegram } from "@page/lib/telegram";
import type { Phone } from "@server/types";
import { useQuery } from "@tanstack/react-query";
import { Copy } from "lucide-react";
import { QRCodeSVG } from "qrcode.react";
import { useEffect, useEffectEvent, useRef } from "react";
import { toast } from "sonner";

interface PairingSheetProps {
  open: boolean;
  phones: Phone[];
  onClose: () => void;
}

export const PairingSheet = ({ open, phones, onClose }: PairingSheetProps) => (
  <Sheet open={open} onOpenChange={(next) => !next && onClose()}>
    <SheetContent
      side="bottom"
      className="mx-auto max-h-[min(92%,calc(100%-var(--safe-top)))] max-w-md gap-0 overflow-y-auto rounded-t-3xl pb-safe-bottom"
    >
      <SheetHeader className="p-5 pb-0">
        <SheetTitle>绑定手机</SheetTitle>
        <SheetDescription className="pr-8 text-[15px]">
          用安卓手机的相机扫二维码，或在 TeleSIM 里填下面两项。
        </SheetDescription>
      </SheetHeader>
      <PairingCode phones={phones} onPaired={onClose} />
    </SheetContent>
  </Sheet>
);

const PairingCode = ({
  phones,
  onPaired,
}: {
  phones: Phone[];
  onPaired: () => void;
}) => {
  const now = useNow(1000);
  const pairing = useQuery({
    queryKey: ["pairing"],
    queryFn: async () => unwrap(await api.pairings.post()),
    // Every opening gets its own code, which must not change while in use.
    gcTime: 0,
    staleTime: "static",
  });
  usePaired(phones, onPaired);

  const { data, error, isFetching, refetch } = pairing;
  if (error && !isFetching)
    return <ErrorState error={error} onRetry={() => void refetch()} />;

  const left = data ? data.expiresAt - now : 0;
  const expired = data !== undefined && left <= 0;

  return (
    <div className="flex flex-col items-center gap-5 p-5">
      {/* Always dark on light: many cameras cannot read the opposite. */}
      <div className="relative rounded-2xl border bg-white p-4">
        {data ? (
          <QRCodeSVG
            value={data.url}
            size={184}
            title="绑定二维码"
            className={expired ? "opacity-10" : undefined}
          />
        ) : (
          <Skeleton className="size-46" />
        )}
        {expired && (
          <div className="absolute inset-0 grid place-items-center">
            <Button onClick={() => void refetch()}>换一个配对码</Button>
          </div>
        )}
      </div>

      <dl className="w-full divide-y rounded-2xl border">
        <Field
          label="服务器地址"
          value={data?.server}
          copyLabel="复制服务器地址"
          onCopy={() => data && copyText(data.server)}
        />
        <Field
          label="配对码"
          value={data && `${data.code.slice(0, 4)} ${data.code.slice(4)}`}
          copyLabel="复制配对码"
          large
          onCopy={() => data && copyText(data.code)}
        />
      </dl>

      <p className="min-h-5 text-[13px] text-muted-foreground tabular-nums">
        {data &&
          (expired
            ? "配对码已过期"
            : `${formatTimer(left)} 后过期，只能用一次。绑定成功后这里会自动关闭。`)}
      </p>
    </div>
  );
};

const Field = ({
  label,
  value,
  copyLabel,
  large,
  onCopy,
}: {
  label: string;
  value: string | undefined;
  copyLabel: string;
  large?: boolean;
  onCopy: () => void;
}) => (
  <div className="flex items-center gap-2 py-2 pr-2 pl-4">
    <div className="min-w-0 flex-1">
      <dt className="text-[13px] text-muted-foreground">{label}</dt>
      <dd
        className={
          large
            ? "h-8 text-2xl leading-8 font-semibold tracking-wide tabular-nums"
            : "h-6 truncate text-base"
        }
      >
        {value ?? <Skeleton className="mt-1 h-4 w-36" />}
      </dd>
    </div>
    <Button
      variant="ghost"
      size="icon"
      aria-label={copyLabel}
      disabled={!value}
      onClick={onCopy}
    >
      <Copy />
    </Button>
  </div>
);

/** Notices a phone that was not there when the code was shown. */
const usePaired = (phones: Phone[], onPaired: () => void) => {
  // Binding a listed phone again counts as well, so IDs alone are not enough.
  const known = useRef(
    new Map(phones.map((phone) => [phone.id, phone.pairedAt])),
  );
  const added = phones.find(
    ({ id, pairedAt }) => known.current.get(id) !== pairedAt,
  );
  const addedId = added?.id;
  const notify = useEffectEvent(() => {
    telegram.feedback("success");
    toast.success(`已绑定 ${added?.name}`);
    onPaired();
  });

  useEffect(() => {
    if (addedId) notify();
  }, [addedId]);
};
