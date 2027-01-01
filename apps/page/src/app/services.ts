import { applyEvent } from "@page/lib/cache";
import { LiveSocket } from "@page/lib/live-socket";
import { queryClient } from "@page/lib/query-client";
import { telegram } from "@page/lib/telegram";
import { CallController } from "@page/modules/calls/call-controller";

const url = new URL("/api/ws", window.location.href);
url.protocol = url.protocol === "https:" ? "wss:" : "ws:";

export const socket = new LiveSocket({
  url: url.href,
  initData: telegram.initData,
});

export const calls = new CallController(socket, queryClient);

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
