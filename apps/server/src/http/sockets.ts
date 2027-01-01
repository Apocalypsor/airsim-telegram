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
  open(socket: ServerWebSocket<Connection>): void;
  text(text: string): void;
  binary(data: Uint8Array): void;
  close(): void;
}

const COMMANDS = /^\/v2\/devices\/([^/]+)\/commands\/connect$/;
const MEDIA = /^\/v1\/calls\/([0-9a-f-]{36})\/connect$/i;
const AUTH_TIMEOUT_MS = 10_000;
/** More than half a second of queued sound is worth less than staying current. */
const MAX_QUEUED_AUDIO_BYTES = AUDIO_SAMPLE_RATE;

export const createSockets = ({
  events,
  phones,
  calls,
  commands,
  authorize,
}: Services) => {
  const pages = new Set<AppClient>();
  const broadcast = (event: ServerEvent) => {
    for (const page of pages) page.send(event);
  };

  events.on("phone", (phone) => broadcast({ type: "phone", phone }));
  events.on("phoneRemoved", (id) => broadcast({ type: "phone.removed", id }));
  events.on("message", (message) => broadcast({ type: "message", message }));
  events.on("call", (call) => broadcast({ type: "call", call }));

  const commandConnection = (phoneId: string, secret: string) => {
    const phone = phones.authenticate(phoneId, secret);
    if (!phone) return null;

    let channel: CommandSocket;
    const connection: Connection = {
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
      open: (opened) => {
        socket = opened;
        timeout = setTimeout(
          () => socket.close(4401, "unauthorized"),
          AUTH_TIMEOUT_MS,
        );
      },
      text: (text) => {
        const command = parse(text) as Partial<ClientCommand>;

        if (!client) {
          if (command.type !== "auth" || !authorize(command.initData ?? ""))
            return socket.close(4401, "unauthorized");
          clearTimeout(timeout);
          client = {
            send: (event) => void socket.send(JSON.stringify(event)),
            sendAudio: (frame) => sendAudio(socket, frame),
          };
          pages.add(client);
          client.send({ type: "ready" });
          return;
        }

        switch (command.type) {
          case "call.join":
            return calls.join(client, command.id ?? "");
          case "call.answer":
            return calls.answer(client, command.id ?? "");
          case "call.hangup":
            calls.hangUp(command.id ?? "");
            return;
          case "call.dtmf":
            return calls.dtmf(client, command.id ?? "", command.digit ?? "");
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
        commandConnection(decodeURIComponent(phoneId), secret) ??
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

    handler: {
      // Bun pings idle peers, so a phone that changed networks is noticed here.
      idleTimeout: 30,
      maxPayloadLength: 64 * 1024,
      open: (socket) => socket.data.open(socket),
      message: (socket, message) =>
        typeof message === "string"
          ? socket.data.text(message)
          : socket.data.binary(message),
      close: (socket) => socket.data.close(),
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

const refuse = (status: number, error: string) =>
  Response.json({ error }, { status });
