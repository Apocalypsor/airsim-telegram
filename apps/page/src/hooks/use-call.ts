import { calls, socket } from "@page/app/services";
import { useCallsQuery } from "@page/hooks/use-calls-query";
import { useSyncExternalStore } from "react";

export const useCallState = () =>
  useSyncExternalStore(calls.subscribe, calls.getState);

export const useLiveStatus = () =>
  useSyncExternalStore(socket.subscribe, () => socket.status);

/** What is going on right now that this page can do something about. */
export const useLiveCalls = () => {
  const { id } = useCallState();
  const { data } = useCallsQuery();
  const live =
    data?.pages[0]?.filter(
      (call) =>
        calls.isLive(call) &&
        (call.phase === "ringing" || call.answeredOn === "app"),
    ) ?? [];

  return {
    ringing: live.find(({ phase }) => phase === "ringing"),
    waiting: live.find(calls.isWaiting),
    /** The call of this page comes first when there are several. */
    current: live.find((call) => call.id === id) ?? live[0],
  };
};
