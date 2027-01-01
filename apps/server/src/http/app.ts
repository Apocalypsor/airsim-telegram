import type { CallService } from "@server/calls/service";
import type { MessageService } from "@server/messages/service";
import type { PhoneService } from "@server/phones/service";
import { AppError } from "@server/utils/errors";
import { log } from "@server/utils/log";
import { Elysia, t } from "elysia";

interface Services {
  phones: PhoneService;
  messages: MessageService;
  calls: CallService;
  publicUrl: string;
  botUsername: () => string;
  /** Whether this initData belongs to the owner. */
  authorize: (initData: string) => boolean;
}

const uuid = t.String({ format: "uuid" });
const SCHEME = "tma ";

/** The Mini App's interface. The page derives its types from `AppApi`. */
export const appRoutes = ({
  phones,
  messages,
  calls,
  publicUrl,
  botUsername,
  authorize,
}: Services) =>
  new Elysia({ prefix: "/api" })
    .onError(({ error, code, status }) => {
      if (error instanceof AppError)
        return status(error.status, {
          code: error.code,
          message: error.message,
        });

      if (code === "VALIDATION" || code === "PARSE")
        return status(400, {
          code: "INVALID_INPUT",
          message: "请求内容不正确",
        });

      if (code === "NOT_FOUND")
        return status(404, { code: "NOT_FOUND", message: "接口不存在" });

      log("http_failed", {
        reason: error instanceof Error ? error.name : "unknown",
      });
      return status(500, {
        code: "INTERNAL_ERROR",
        message: "服务器出错了，请稍后再试",
      });
    })

    .onBeforeHandle(({ headers }) => {
      const header = headers.authorization ?? "";
      if (!header.startsWith(SCHEME) || !authorize(header.slice(SCHEME.length)))
        throw new AppError(
          401,
          "UNAUTHORIZED",
          "登录已失效，请从 Telegram 重新打开",
        );
    })

    .get("/session", () => ({
      botUsername: botUsername(),
      phones: phones.list(),
    }))

    .post("/pairings", () => {
      const { code, expiresAt } = phones.codes.create();
      const server = new URL(publicUrl).host;
      return {
        code,
        expiresAt,
        server,
        // The code stays out of server and proxy logs behind the hash.
        url: `${publicUrl}/pair#${code}`,
      };
    })

    .delete(
      "/phones/:id",
      ({ params }) => {
        // Without its credentials the phone could no longer be told to hang up.
        if (calls.isLive(params.id))
          throw new AppError(409, "PHONE_BUSY", "正在通话，请先挂断再解绑");
        phones.remove(params.id);
        return { removed: true };
      },
      { params: t.Object({ id: uuid }) },
    )

    .get("/threads", () => messages.threads())

    .post(
      "/threads/read",
      ({ body }) => {
        messages.markRead(body.phoneId, body.peer);
        return { read: true };
      },
      { body: t.Object({ phoneId: uuid, peer: t.String() }) },
    )

    .get(
      "/messages",
      ({ query }) => messages.page(query.phoneId, query.peer, query.before),
      {
        query: t.Object({
          phoneId: uuid,
          peer: t.String(),
          before: t.Optional(uuid),
        }),
      },
    )

    .post("/messages", ({ body }) => messages.send(body), {
      body: t.Object({
        id: uuid,
        phoneId: uuid,
        to: t.String({ maxLength: 60 }),
        body: t.String({ maxLength: 2000 }),
        simId: t.Optional(t.String({ maxLength: 512 })),
      }),
    })

    .get("/calls", ({ query }) => calls.page(query.before), {
      query: t.Object({ before: t.Optional(uuid) }),
    })

    .get("/calls/:id", ({ params }) => calls.get(params.id), {
      params: t.Object({ id: uuid }),
    })

    .post("/calls", ({ body }) => calls.dial(body), {
      body: t.Object({
        id: uuid,
        phoneId: uuid,
        number: t.String({ maxLength: 60 }),
        simId: t.Optional(t.String({ maxLength: 512 })),
      }),
    });

export type AppApi = ReturnType<typeof appRoutes>;
