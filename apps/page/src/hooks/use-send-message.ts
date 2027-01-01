import { api, unwrap } from "@page/lib/api";
import { backoff } from "@page/lib/backoff";
import { putMessage } from "@page/lib/cache";
import { isUncertain } from "@page/lib/request-error";
import type { Message } from "@server/types";
import {
  type MutationState,
  useMutation,
  useMutationState,
  useQueryClient,
} from "@tanstack/react-query";

export interface Draft {
  /** Sending the same ID again never sends the SMS twice. */
  id: string;
  phoneId: string;
  to: string;
  body: string;
  simId?: string;
  at: number;
  /** The failed message on the server that this one replaces. */
  retryOf?: string;
}

const SEND = ["send-message"];
const ATTEMPTS = 6;

export const useSendMessage = () => {
  const client = useQueryClient();

  const { mutate } = useMutation({
    mutationKey: SEND,
    mutationFn: async ({
      at: _at,
      retryOf: _retryOf,
      ...draft
    }: Draft): Promise<Message> => unwrap(await api.messages.post(draft)),
    // An unknown outcome is settled by asking again with the same ID.
    retry: (failures, error) => isUncertain(error) && failures < ATTEMPTS,
    retryDelay: (attempt) => backoff(attempt),
    networkMode: "always",
    // A message that was never sent exists only here.
    gcTime: Number.POSITIVE_INFINITY,
    onSuccess: (message) => putMessage(client, message),
  });

  const find = (matches: (draft: Draft) => boolean) =>
    client.getMutationCache().find({
      mutationKey: SEND,
      predicate: ({ state }) => {
        const draft = draftOf(state);
        return draft !== undefined && matches(draft);
      },
    });

  return {
    send: (draft: Omit<Draft, "id" | "at">) => {
      const { retryOf } = draft;
      // A double tap must not replace the same message twice.
      if (retryOf && find((other) => other.retryOf === retryOf)) return;
      mutate({ ...draft, id: crypto.randomUUID(), at: Date.now() });
    },

    /**
     * Replaces a failed draft. It only gets a new ID when it certainly was not
     * sent; otherwise the SMS could go out twice.
     */
    retry: (draft: Draft, error: Error | null) => {
      const failed = find(({ id }) => id === draft.id);
      if (failed?.state.status !== "error") return;
      client.getMutationCache().remove(failed);

      const id = isUncertain(error) ? draft.id : crypto.randomUUID();
      mutate({ ...draft, id, at: Date.now() });
    },
  };
};

/** Messages written on this page for one number, whatever became of them. */
export const useDrafts = (phoneId: string, peer: string) =>
  useMutationState({
    filters: {
      mutationKey: SEND,
      predicate: ({ state }) => {
        const draft = draftOf(state);
        return draft?.phoneId === phoneId && draft.to === peer;
      },
    },
    select: ({ state }) => ({
      draft: state.variables as Draft,
      error: state.error,
      message: state.data as Message | undefined,
    }),
  });

const draftOf = (state: MutationState<unknown, Error, unknown, unknown>) =>
  state.variables as Draft | undefined;
