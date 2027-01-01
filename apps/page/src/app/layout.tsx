import { ConnectionBanner } from "@page/app/connection-banner";
import { TabBar } from "@page/app/tab-bar";
import { useCallState, useLiveCalls } from "@page/hooks/use-call";
import { useGoBack } from "@page/hooks/use-go-back";
import { useWakeLock } from "@page/hooks/use-wake-lock";
import { telegram } from "@page/lib/telegram";
import { CallBar } from "@page/modules/calls/call-bar";
import { IncomingCall } from "@page/modules/calls/incoming-call";
import { Outlet, useLocation } from "@tanstack/react-router";
import { useEffect, useState } from "react";

const TABS = ["/messages", "/calls", "/phones"];

export const Layout = () => {
  const location = useLocation();
  const goBack = useGoBack();
  const { ringing, current } = useLiveCalls();
  const [ignored, setIgnored] = useState<string | null>(null);

  const isTab = TABS.includes(location.pathname);
  const hasBack = !isTab || "bind" in location.search;
  const onCallScreen = location.pathname.startsWith("/call/");
  const incoming =
    ringing?.id !== ignored && location.pathname !== `/call/${ringing?.id}`
      ? ringing
      : undefined;

  const { step } = useCallState();
  const inCall = step !== null && step !== "taken";
  useWakeLock(inCall);
  useEffect(() => (inCall ? telegram.keepOpen() : undefined), [inCall]);
  useEffect(
    () => (hasBack ? telegram.onBack(goBack) : undefined),
    [hasBack, goBack],
  );

  return (
    <div className="flex h-full flex-col pt-safe-top">
      {current && current !== incoming && !onCallScreen && (
        <CallBar call={current} />
      )}
      {!onCallScreen && <ConnectionBanner />}
      <div className="flex min-h-0 flex-1 flex-col">
        <Outlet />
      </div>
      {isTab && <TabBar />}
      {incoming && (
        <IncomingCall
          call={incoming}
          onIgnore={() => setIgnored(incoming.id)}
        />
      )}
    </div>
  );
};
