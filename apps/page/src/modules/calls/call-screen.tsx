import { calls } from "@page/app/services";
import { ErrorState } from "@page/components/page-state";
import { Button } from "@page/components/ui/button";
import { Skeleton } from "@page/components/ui/skeleton";
import { useArmed, useSurface } from "@page/hooks/use-armed";
import { useCallState, useLiveStatus } from "@page/hooks/use-call";
import { useCallQuery } from "@page/hooks/use-calls-query";
import { useGoBack } from "@page/hooks/use-go-back";
import { usePhones } from "@page/hooks/use-session-query";
import { lineHint } from "@page/lib/lines";
import type { CallState } from "@page/modules/calls/call-controller";
import { CallTimer } from "@page/modules/calls/call-timer";
import { callerName, describeCall } from "@page/modules/calls/describe";
import { Keypad } from "@page/modules/calls/keypad";
import { MicrophoneHelp } from "@page/modules/calls/microphone-help";
import { RoundButton } from "@page/modules/calls/round-button";
import { useRinging } from "@page/modules/calls/use-ringing";
import type { Call } from "@server/types";
import { cn } from "cn";
import { Grip, Mic, MicOff, Phone, Volume2 } from "lucide-react";
import { type ReactNode, useEffect, useState } from "react";

interface CallFrameProps {
  call?: Call;
  /** Replaces the caller while nothing is known yet. */
  name?: ReactNode;
  status?: ReactNode;
  detail?: ReactNode;
  panel?: ReactNode;
  ringing?: boolean;
  /** Makes room for the keypad. */
  compact?: boolean;
  children?: ReactNode;
}

const LEAVE_MS = 2000;
/** A reason takes longer to read than an outcome. */
const LEAVE_AFTER_ERROR_MS = 8000;

export const CallScreen = ({ id }: { id: string }) => {
  const goBack = useGoBack();
  const { data: call, error, refetch } = useCallQuery(id);
  const current = useCallState();
  const state = current.id === id ? current : null;

  const ended = call !== undefined && !calls.isLive(call);
  const waiting = call !== undefined && calls.isWaiting(call);
  const own = Boolean(state?.step && state.step !== "taken");
  // A dial that failed this way never left the page. Every other call goes on.
  const notDialled = Boolean(state?.problem) && state?.action === "dial";
  const armed = useArmed();
  const keys = useKeypad(call);
  useRinging(waiting || (call?.phase === "ringing" && !ended && !own));
  useSurface(
    ended
      ? "ended"
      : notDialled
        ? "not dialled"
        : own
          ? "own"
          : (call?.phase ?? "loading"),
  );

  useEffect(() => {
    if (!ended) return;
    const timer = setTimeout(
      goBack,
      call.error ? LEAVE_AFTER_ERROR_MS : LEAVE_MS,
    );
    return () => clearTimeout(timer);
  }, [ended, call?.error, goBack]);

  if (!call)
    return error ? (
      <ErrorState error={error} onRetry={() => void refetch()} />
    ) : (
      <CallFrame name={<Skeleton className="h-9 w-48" />} />
    );

  if (ended)
    return (
      <CallFrame
        call={call}
        status={call.outcome === "failed" ? "拨号失败" : "通话已结束"}
        detail={
          call.error ? (
            <p className="max-w-xs text-[15px] text-balance text-destructive">
              {call.error}
            </p>
          ) : (
            call.phase === "ended" && <Notice>{describeCall(call)}</Notice>
          )
        }
      >
        <Button variant="secondary" size="lg" className="px-8" onClick={goBack}>
          返回
        </Button>
      </CallFrame>
    );

  if (state?.problem && notDialled)
    return (
      <CallFrame
        call={call}
        detail={<MicrophoneHelp problem={state.problem} action="dial" />}
      >
        <div className="flex gap-3">
          <Button
            variant="secondary"
            size="lg"
            className="px-8"
            onClick={goBack}
          >
            返回
          </Button>
          <Button
            size="lg"
            className="px-8"
            aria-disabled={!armed}
            onClick={() => armed && calls.retry()}
          >
            重试
          </Button>
        </div>
      </CallFrame>
    );

  if (state && own) return <OwnCall call={call} state={state} />;

  const hangUp = () => calls.hangUp(id);

  if (call.phase === "ringing")
    return (
      <CallFrame
        call={call}
        ringing
        status="来电"
        detail={
          state?.problem ? (
            <MicrophoneHelp problem={state.problem} action={state.action} />
          ) : (
            state?.notice && <Notice>{state.notice}</Notice>
          )
        }
      >
        <div className="flex w-full max-w-72 justify-between">
          <RoundButton tone="end" icon={Phone} label="拒接" onClick={hangUp} />
          <RoundButton
            tone="answer"
            icon={Phone}
            label="接听"
            onClick={() => calls.answer(id)}
          />
        </div>
      </CallFrame>
    );

  if (call.answeredOn === "phone")
    return (
      <CallFrame call={call} status="已在手机上接听">
        <Button variant="secondary" size="lg" className="px-8" onClick={goBack}>
          返回
        </Button>
      </CallFrame>
    );

  return (
    <CallFrame
      call={call}
      compact={keys.typing}
      status={<Progress call={call} />}
      panel={keys.panel}
      detail={
        keys.typing ? null : state?.problem ? (
          <MicrophoneHelp problem={state.problem} action={state.action} />
        ) : (
          <Notice>
            {waiting
              ? "电话接通了，对方正在等。请点“回到通话”，不然 20 秒内会自动挂断"
              : state?.step === "taken"
                ? "声音已经转到另一个页面"
                : "这通电话的声音不在这个页面"}
          </Notice>
        )
      }
    >
      <div className="flex w-full max-w-72 justify-between">
        <RoundButton tone="end" icon={Phone} label="挂断" onClick={hangUp} />
        {/* A call answered in Telegram itself has no keys there. */}
        {!waiting && keys.toggle}
        <RoundButton
          tone="answer"
          icon={Phone}
          label="回到通话"
          onClick={() => calls.join(id)}
        />
      </div>
    </CallFrame>
  );
};

/** A call whose sound is, or is about to be, on this page. */
const OwnCall = ({ call, state }: { call: Call; state: CallState }) => {
  const connected = useLiveStatus() === "open";
  const { typing, toggle: toggleKeypad, panel } = useKeypad(call);
  const active = call.phase === "active";

  const status = () => {
    if (state.step === "microphone") return "正在打开麦克风";
    if (!connected) return "正在重新连接";
    if (call.phase === "ringing") return "正在接听";
    if (active && state.media !== "live") return "正在接通声音";
    return <Progress call={call} />;
  };

  const mute = (
    <RoundButton
      icon={state.muted ? MicOff : Mic}
      label={state.muted ? "取消静音" : "静音"}
      pressed={state.muted}
      onClick={() => calls.toggleMute()}
    />
  );
  const end = (
    <RoundButton
      tone="end"
      icon={Phone}
      label="挂断"
      onClick={() => calls.hangUp(call.id)}
    />
  );

  return (
    <CallFrame
      call={call}
      compact={typing}
      ringing={call.phase === "dialing"}
      status={status()}
      detail={
        state.health === "blocked" ? (
          <Button size="lg" onClick={() => calls.restoreAudio()}>
            <Volume2 />
            点一下恢复声音
          </Button>
        ) : state.health === "recovering" ? (
          <Notice>正在恢复声音</Notice>
        ) : (
          active &&
          !typing && (
            <Notice>通话时请让这个页面留在最前面，锁屏或切走会没有声音</Notice>
          )
        )
      }
      panel={panel}
    >
      {typing ? (
        // One row, so that the keypad fits on small phones too.
        <div className="flex justify-center gap-2">
          {mute}
          {end}
          {toggleKeypad}
        </div>
      ) : (
        <div className="flex flex-col items-center gap-6 short:gap-3">
          <div className="flex justify-center gap-2">
            {mute}
            {toggleKeypad}
            {state.speaker !== null && (
              <RoundButton
                icon={Volume2}
                label="扬声器"
                pressed={state.speaker}
                onClick={() => void calls.toggleSpeaker()}
              />
            )}
          </div>
          {end}
        </div>
      )}
    </CallFrame>
  );
};

/** The keys for voice menus, with the button that shows and hides them. */
const useKeypad = (call: Call | undefined) => {
  const [shown, setShown] = useState(false);
  const [digits, setDigits] = useState("");
  const active = call?.phase === "active";
  const typing = shown && active;

  return {
    typing,
    toggle: (
      <RoundButton
        icon={Grip}
        label="键盘"
        pressed={typing}
        disabled={!active}
        onClick={() => setShown((shown) => !shown)}
      />
    ),
    panel: call && typing && (
      <div className="flex flex-col items-center gap-3">
        <output
          aria-label="已按的键"
          className="h-9 max-w-64 truncate text-[28px] leading-9 tabular-nums [direction:rtl]"
        >
          <bdi>{digits}</bdi>
        </output>
        <Keypad
          className="gap-y-2"
          onPress={(digit) => {
            setDigits((all) => all + digit);
            calls.pressKey(call.id, digit);
          }}
        />
      </div>
    ),
  };
};

const Progress = ({ call }: { call: Call }) =>
  call.phase === "active" && call.answeredAt !== null ? (
    <CallTimer since={call.answeredAt} />
  ) : (
    describeCall(call)
  );

const Notice = ({ children }: { children: ReactNode }) => (
  <p className="max-w-xs text-[15px] text-balance text-muted-foreground">
    {children}
  </p>
);

const CallFrame = ({
  call,
  name,
  status,
  detail,
  panel,
  ringing = false,
  compact = false,
  children,
}: CallFrameProps) => {
  const phones = usePhones();
  const hint = call && lineHint(phones, call);

  return (
    <main className="mx-auto flex min-h-0 w-full max-w-md flex-1 flex-col items-center overflow-y-auto px-5 pt-6 pb-[calc(var(--safe-bottom)+1.5rem)] text-center">
      <div
        className={cn(
          "flex w-full flex-col items-center",
          !compact && "pt-[8dvh] short:pt-0",
        )}
      >
        {!compact && (
          <div className="relative mb-6 grid size-24 place-items-center short:mb-3 short:size-16 rounded-full bg-primary/12 text-primary">
            {ringing && (
              <span className="absolute inset-0 animate-ring rounded-full bg-primary/40" />
            )}
            <Phone aria-hidden="true" className="size-9" strokeWidth={1.6} />
          </div>
        )}
        <h1 className="flex max-w-full justify-center truncate text-[30px] leading-tight font-semibold tracking-tight">
          {call ? callerName(call) : name}
        </h1>
        {call?.name && !compact && (
          <p className="mt-0.5 text-base text-muted-foreground tabular-nums">
            {call.number}
          </p>
        )}
        <p role="status" className="mt-1.5 min-h-7 text-lg">
          {status}
        </p>
        {hint && !compact && (
          <p className="mt-0.5 text-[13px] text-muted-foreground">{hint}</p>
        )}
      </div>
      <div className="flex w-full flex-1 flex-col items-center justify-center gap-4 py-5">
        {detail}
        {panel}
      </div>
      {children}
    </main>
  );
};
