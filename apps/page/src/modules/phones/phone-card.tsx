import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "@page/components/ui/alert-dialog";
import { Button } from "@page/components/ui/button";
import { useNow } from "@page/hooks/use-now";
import { api, unwrap } from "@page/lib/api";
import { applyEvent } from "@page/lib/cache";
import { formatAgo } from "@page/lib/format";
import { simTitle } from "@page/lib/lines";
import { Signal } from "@page/modules/phones/signal";
import type { Battery, Phone } from "@server/types";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { cn } from "cn";
import {
  BatteryCharging,
  BatteryFull,
  BatteryLow,
  BatteryMedium,
} from "lucide-react";
import { toast } from "sonner";

export const PhoneCard = ({ phone }: { phone: Phone }) => {
  const client = useQueryClient();
  const now = useNow(30_000);
  const remove = useMutation({
    mutationFn: async () => unwrap(await api.phones({ id: phone.id }).delete()),
    onSuccess: () => {
      applyEvent(client, { type: "phone.removed", id: phone.id });
      toast.success(`已解除绑定 ${phone.name}`);
    },
    onError: (error) => toast.error(error.message),
  });

  const { name, model, online, lastSeenAt, battery, sims } = phone;

  return (
    <section
      aria-label={name}
      className="overflow-hidden rounded-2xl border bg-card text-card-foreground"
    >
      <div className="flex items-start gap-3 px-4 pt-4 pb-3">
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-[17px] font-semibold">{name}</h2>
          {model && model !== name && (
            <p className="truncate text-[13px] text-muted-foreground">
              {model}
            </p>
          )}
          <p className="mt-1 flex items-center gap-1.5 text-[15px]">
            <span
              className={cn(
                "size-2 rounded-full",
                online ? "bg-success" : "bg-muted-foreground/50",
              )}
            />
            {online ? "在线" : "不在线"}
            {!online && lastSeenAt !== null && (
              <span className="text-muted-foreground">
                上次在线 {formatAgo(lastSeenAt, now)}
              </span>
            )}
          </p>
        </div>
        {battery && <BatteryLevel battery={battery} />}
      </div>

      <ul className="border-t">
        {sims.length === 0 && (
          <li className="px-4 py-3 text-[15px] text-muted-foreground">
            还没有收到 SIM 卡信息
          </li>
        )}
        {sims.map((sim) => (
          <li
            key={sim.id}
            className="flex min-h-13 items-center gap-3 px-4 py-2 not-last:border-b"
          >
            <span className="min-w-0 flex-1">
              <span className="block truncate text-[15px] font-medium">
                {simTitle(sim)}
              </span>
              {sim.number && (
                <span className="block truncate text-[13px] text-muted-foreground tabular-nums">
                  {sim.number}
                </span>
              )}
            </span>
            <Signal level={sim.signal} />
          </li>
        ))}
      </ul>

      <AlertDialog>
        <AlertDialogTrigger asChild>
          <Button
            variant="ghost"
            disabled={remove.isPending}
            className="w-full rounded-none border-0 border-t border-border font-normal text-destructive hover:text-destructive"
          >
            解除绑定
          </Button>
        </AlertDialogTrigger>
        <AlertDialogContent>
          <AlertDialogHeader>
            <AlertDialogTitle>解除绑定 {name}？</AlertDialogTitle>
            <AlertDialogDescription>
              这台手机的来电和短信不再发到这里，记录也会隐藏。以后可以重新绑定。
            </AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter>
            <AlertDialogCancel>取消</AlertDialogCancel>
            <AlertDialogAction
              variant="destructive"
              onClick={() => remove.mutate()}
            >
              解除绑定
            </AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
    </section>
  );
};

const BatteryLevel = ({
  battery: { percent, charging },
}: {
  battery: Battery;
}) => {
  const Icon = charging
    ? BatteryCharging
    : percent > 70
      ? BatteryFull
      : percent > 20
        ? BatteryMedium
        : BatteryLow;

  return (
    <p
      className={cn(
        "flex items-center gap-1 text-[15px] text-muted-foreground tabular-nums",
        percent <= 20 && !charging && "text-destructive",
      )}
    >
      <Icon aria-hidden="true" className="size-5" />
      <span className="sr-only">{charging ? "正在充电，电量" : "电量"}</span>
      {percent}%
    </p>
  );
};
