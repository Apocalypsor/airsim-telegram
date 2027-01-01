import type { CallService } from "@server/calls/service";
import type { MessageService } from "@server/messages/service";
import type { CommandQueue } from "@server/phones/commands";
import type { PhoneService } from "@server/phones/service";
import { simLabel } from "@server/phones/telemetry";
import { AppError } from "@server/utils/errors";
import { Elysia, t } from "elysia";

interface Services {
  phones: PhoneService;
  messages: MessageService;
  calls: CallService;
  commands: CommandQueue;
  botUsername: () => string;
}

const UUID =
  "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$";
/** A carrier clock may run ahead; anything further off is not a real time. */
const MAX_FUTURE_MS = 5 * 60_000;

/** Every request but pairing proves the phone's identity in its body. */
const identified = <T extends Parameters<typeof t.Object>[0]>(fields: T) =>
  t.Object(
    {
      device_id: t.String({ maxLength: 128 }),
      device_secret: t.String({ maxLength: 512 }),
      ...fields,
    },
    { additionalProperties: true },
  );

/** The interface AirSIM's Android agent speaks. See docs/protocol.md. */
export const agentRoutes = ({
  phones,
  messages,
  calls,
  commands,
  botUsername,
}: Services) => {
  const authenticate = (body: { device_id: string; device_secret: string }) => {
    const phone = phones.authenticate(body.device_id, body.device_secret);
    if (!phone) throw new AppError(401, "unauthorized", "unauthorized");
    return phone;
  };

  return new Elysia()
    .onError(({ error, code, status }) => {
      if (error instanceof AppError)
        return status(error.status, { error: error.code });
      if (code === "VALIDATION" || code === "PARSE")
        return status(400, { error: "invalid_request" });
    })

    .post(
      "/v1/pair",
      ({ body }) => {
        const { id, secret } = phones.pair({
          code: body.code.replace(/\D/g, ""),
          agentId: body.agent_id,
          name: body.device_name?.trim() || body.model?.trim() || "安卓手机",
          model: [body.manufacturer, body.model]
            .filter(Boolean)
            .join(" ")
            .trim(),
        });

        return {
          device_id: id,
          device_secret: secret,
          bot_username: botUsername(),
        };
      },
      {
        body: t.Object({
          code: t.String({ maxLength: 32 }),
          agent_id: t.String({ minLength: 1, maxLength: 128 }),
          device_name: t.Optional(t.String({ maxLength: 100 })),
          manufacturer: t.Optional(t.String({ maxLength: 100 })),
          model: t.Optional(t.String({ maxLength: 100 })),
        }),
      },
    )

    .post(
      "/v1/devices/register",
      ({ body }) => {
        phones.touch(authenticate(body));
        return { registered: true };
      },
      { body: identified({}) },
    )

    .post(
      "/v1/events/heartbeat",
      ({ body, status }) => {
        phones.heartbeat(authenticate(body), body);
        return status(202, { received: true });
      },
      { body: identified({}) },
    )

    .post(
      "/v1/events/sms",
      ({ body, status }) => {
        const phone = authenticate(body);
        const at = receivedAt(body);

        // The phone discards an SMS on exactly this answer and retries on
        // every other failure.
        if (!body.delivery_id || !body.content?.trim() || !at)
          return status(400, { error: "invalid incoming SMS" });

        messages.receive(phone, {
          deliveryId: body.delivery_id,
          sender: body.sender ?? "",
          name: body.sender_name ?? "",
          body: body.content,
          sim: body.sim_slot ?? "",
          at,
        });
        return status(202, { received: true });
      },
      {
        body: identified({
          delivery_id: t.Optional(t.String()),
          sender: t.Optional(t.String()),
          sender_name: t.Optional(t.String()),
          content: t.Optional(t.String()),
          sim_slot: t.Optional(t.String()),
          timestamp: t.Optional(t.String()),
          received_at_ms: t.Optional(t.Number()),
        }),
      },
    )

    .post(
      "/v2/events/call",
      ({ body, status }) => {
        calls.incoming(authenticate(body), {
          id: body.call_uuid.toLowerCase(),
          agentCallId: body.call_id,
          generation: body.generation,
          secret: body.call_secret,
          number: body.number ?? "",
          name: body.caller_name ?? "",
          sim: simLabel(body.slot_index ?? -1),
        });
        return status(202, { received: true });
      },
      {
        body: identified({
          call_id: t.String({ minLength: 1, maxLength: 128 }),
          call_uuid: t.String({ pattern: UUID }),
          generation: t.Integer({ minimum: 1 }),
          call_secret: t.String({ minLength: 24, maxLength: 256 }),
          number: t.Optional(t.String({ maxLength: 100 })),
          caller_name: t.Optional(t.String({ maxLength: 200 })),
          slot_index: t.Optional(t.Integer()),
        }),
      },
    )

    .post(
      "/v2/events/call-state",
      ({ body, status }) => {
        const phone = authenticate(body);
        const known = calls.report(
          phone,
          body.call_uuid.toLowerCase(),
          body.phase,
        );
        return known
          ? status(202, { received: true })
          : status(404, { error: "call_not_found" });
      },
      {
        body: identified({
          call_uuid: t.String({ pattern: UUID }),
          phase: t.String(),
        }),
      },
    )

    .post(
      "/v2/commands/pull",
      ({ body }) => {
        const phone = authenticate(body);
        phones.touch(phone);
        return { commands: commands.pull(phone.id) };
      },
      { body: identified({}) },
    )

    .post(
      "/v2/commands/complete",
      ({ body, status }) => {
        commands.complete(authenticate(body).id, body);
        return status(202, { received: true });
      },
      { body: identified({}) },
    );
};

const receivedAt = (body: { received_at_ms?: number; timestamp?: string }) => {
  const latest = Date.now() + MAX_FUTURE_MS;
  const at = [body.received_at_ms, Date.parse(body.timestamp ?? "")].find(
    (value) => value !== undefined && value > 0 && value <= latest,
  );
  return at === undefined ? null : Math.round(at);
};
