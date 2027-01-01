import { fetchCall, placeCall } from "@page/hooks/use-calls-query";
import { applyEvent } from "@page/lib/cache";
import { dialPadPath } from "@page/lib/launch";
import { LiveSocket } from "@page/lib/live-socket";
import { queryClient } from "@page/lib/query-client";
import { telegram } from "@page/lib/telegram";
import { CallAudio } from "@page/modules/calls/audio/call-audio";
import { CallController } from "@page/modules/calls/call-controller";

const url = new URL("/api/ws", window.location.href);
url.protocol = url.protocol === "https:" ? "wss:" : "ws:";

export const socket = new LiveSocket({
  url: url.href,
  initData: telegram.initData,
  page: crypto.randomUUID(),
});

export const calls = new CallController({
  socket,
  client: queryClient,
  openAudio: (options) => new CallAudio(options),
  placeCall,
  fetchCall,
  reload: (action) => {
    // Nothing was dialled, so the address of that call leads nowhere.
    if (action.type === "dial")
      window.history.replaceState(null, "", `#${dialPadPath(action.request)}`);
    window.location.reload();
  },
  feedback: telegram.feedback,
});

/** Opens the connection and keeps it open for as long as the page lives. */
export const startServices = () => {
  socket.onAudio = (frames) => calls.handleAudio(frames);
  socket.onEvent = (event) => {
    calls.handleEvent(event);
    applyEvent(queryClient, event);
  };
  socket.connect();

  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) socket.revive();
  });
  window.addEventListener("online", () => socket.revive());
};
