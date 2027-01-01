import type { CallService } from "@server/calls/service";
import type { AgentMedia, AppClient } from "@server/calls/session";
import type { Events } from "@server/events";
import type { CommandQueue, CommandSocket } from "@server/phones/commands";
import type { PhoneService } from "@server/phones/service";
import {
  AUDIO_SAMPLE_RATE,
  type ClientCommand,
  type ServerEvent,
} from "@server/types";
import type { Server, ServerWebSocket, WebSocketHandler } from "bun";

interface Services {
  events: Events;
  phones: PhoneService;
  calls: CallService;
  commands: CommandQueue;
  authorize: (initData: string) => boolean;
}

/** One upgraded connection, whatever it is used for. */
interface Connection {
  heardAt: number;
  open(socket: ServerWebSocket<Connection>): void;
  text(text: string): void;
  binary(data: Uint8Array): void;
  close(): void;
}

const COMMANDS = /^\/v2\/devices\/([0-9a-f-]{36})\/commands\/connect$/i;
const MEDIA = /^\/v1\/calls\/([0-9a-f-]{36})\/connect$/i;
const AUTH_TIMEOUT_MS = 10_000;
export const defaultLiveness = {
  pingMs: 10_000,
  /** Longer silence, without even answering a ping, means the peer is gone. */
  silenceMs: 30_000,
};
/** More than half a second of queued sound is worth less than staying current. */
const MAX_QUEUED_AUDIO_BYTES = AUDIO_SAMPLE_RATE;

export const createSockets = (
  { events, phones, calls, commands, authorize }: Services,
  liveness = defaultLiveness,
) => {
  const sockets = new Set<ServerWebSocket<Connection>>();
  const pages = new Set<AppClient>();
  const broadcast = (event: ServerEvent) => {
    for (const page of pages) page.send(event);
  };

  events.on("phone", (phone) => broadcast({ type: "phone", phone }));
  events.on("phoneRemoved", (id) => broadcast({ type: "phone.removed", id }));
  events.on("message", (message) => broadcast({ type: "message", message }));
  events.on("call", (call) => broadcast({ type: "call", call }));

  // Bun's own idle timeout restarts with every frame sent, so it would never
  // notice a peer that vanished while sound is streamed to it.
  const watch = setInterval(() => {
    for (const socket of sockets)
      if (Date.now() - socket.data.heardAt > liveness.silenceMs)
        socket.terminate();
      else socket.ping();
  }, liveness.pingMs);
  watch.unref();

  const commandConnection = (phoneId: string, secret: string) => {
    const phone = phones.authenticate(phoneId, secret);
    if (!phone) return null;

    let channel: CommandSocket;
    const connection: Connection = {
      heardAt: Date.now(),
      open: (socket) => {
        channel = {
          send: (text) => void socket.send(text),
          close: (code, reason) => socket.close(code, reason),
        };
        commands.connect(phone, channel);
        phones.touch(phone);
      },
      text: (text) => commands.complete(phone.id, parse(text)),
      binary: () => {},
      close: () => {
        commands.disconnect(phone.id, channel);
        // Counts as offline only when it does not come back soon.
        phones.touch(phone);
      },
    };
    return connection;
  };

  const mediaConnection = (callId: string): Connection => {
    let agent: AgentMedia;
    return {
      heardAt: Date.now(),
      open: (socket) => {
        agent = {
          send: (data) => {
            if (typeof data === "string") socket.send(data);
            else sendAudio(socket, data);
          },
          close: (code, reason) => socket.close(code, reason),
        };
        calls.attachAgent(callId, agent);
      },
      text: (text) => {
        const value = parse(text);
        if (typeof value.status === "string")
          calls.agentStatus(
            callId,
            value.status,
            typeof value.message === "string" ? value.message : "",
          );
      },
      binary: (data) => calls.agentAudio(callId, data),
      close: () => calls.detachAgent(callId, agent),
    };
  };

  const pageConnection = (): Connection => {
    let client: AppClient | null = null;
    let socket: ServerWebSocket<Connection>;
    let timeout: Timer;

    return {
      heardAt: Date.now(),
      open: (opened) => {
        socket = opened;
        // Not 4401: a slow network says nothing about the login.
        timeout = setTimeout(
          () => socket.close(4408, "too slow"),
          AUTH_TIMEOUT_MS,
        );
      },
      text: (text) => {
        const command = parse(text);
        const type = command.type as ClientCommand["type"];
        const id = string(command.id);

        if (!client) {
          if (type !== "auth" || !authorize(string(command.initData)))
            return socket.close(4401, "unauthorized");
          clearTimeout(timeout);
          client = {
            page: string(command.page),
            send: (event) => void socket.send(JSON.stringify(event)),
            sendAudio: (frame) => sendAudio(socket, frame),
          };
          pages.add(client);
          client.send({ type: "ready" });
          return;
        }

        switch (type) {
          case "call.join":
            return calls.join(client, id, command.resume === true);
          case "call.answer":
            return calls.answer(client, id, command.resume === true);
          case "call.hangup":
            calls.hangUp(id);
            return;
          case "call.dtmf":
            return calls.dtmf(client, id, string(command.digit));
        }
      },
      binary: (data) => {
        if (client) calls.clientAudio(client, data);
      },
      close: () => {
        clearTimeout(timeout);
        if (!client) return;
        pages.delete(client);
        calls.detachClient(client);
      },
    };
  };

  const resolve = (
    request: Request,
    url: URL,
  ): Connection | Response | null => {
    const phoneId = COMMANDS.exec(url.pathname)?.[1];
    if (phoneId) {
      const secret =
        request.headers.get("authorization")?.replace(/^Bearer /i, "") ?? "";
      return (
        commandConnection(phoneId.toLowerCase(), secret) ??
        refuse(401, "unauthorized")
      );
    }

    const callId = MEDIA.exec(url.pathname)?.[1]?.toLowerCase();
    if (callId) {
      const verdict = calls.authorizeAgent(
        callId,
        url.searchParams.get("token") ?? "",
      );
      return verdict === 200
        ? mediaConnection(callId)
        : refuse(verdict, "call unavailable");
    }

    return url.pathname === "/api/ws" ? pageConnection() : null;
  };

  return {
    /**
     * Returns undefined when upgraded, a response when refused, and null when
     * the path is not a WebSocket endpoint.
     */
    upgrade(request: Request, url: URL, server: Server<Connection>) {
      const connection = resolve(request, url);
      if (!connection || connection instanceof Response) return connection;
      return server.upgrade(request, { data: connection })
        ? undefined
        : refuse(426, "websocket required");
    },

    stop: () => clearInterval(watch),

    handler: {
      idleTimeout: 0,
      maxPayloadLength: 64 * 1024,
      open: (socket) => {
        sockets.add(socket);
        socket.data.open(socket);
      },
      message: (socket, message) => {
        socket.data.heardAt = Date.now();
        if (typeof message === "string") socket.data.text(message);
        else socket.data.binary(message);
      },
      pong: (socket) => {
        socket.data.heardAt = Date.now();
      },
      close: (socket) => {
        sockets.delete(socket);
        socket.data.close();
      },
    } satisfies WebSocketHandler<Connection>,
  };
};

const sendAudio = (socket: ServerWebSocket<Connection>, frame: Uint8Array) => {
  if (socket.getBufferedAmount() < MAX_QUEUED_AUDIO_BYTES)
    socket.sendBinary(frame);
};

const parse = (text: string): Record<string, unknown> => {
  try {
    const value = JSON.parse(text);
    return typeof value === "object" && value !== null ? value : {};
  } catch {
    return {};
  }
};

/** Anything can arrive before the sender has proven who it is. */
const string = (value: unknown) => (typeof value === "string" ? value : "");

const refuse = (status: number, error: string) =>
  Response.json({ error }, { status });
