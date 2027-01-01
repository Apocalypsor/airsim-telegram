import { api, unwrap } from "@page/lib/api";
import { keys } from "@page/lib/cache";
import type { Message } from "@server/types";
import { useInfiniteQuery } from "@tanstack/react-query";

export const useMessagesQuery = (phoneId: string, peer: string) =>
  useInfiniteQuery({
    queryKey: keys.messages(phoneId, peer),
    queryFn: async ({ pageParam: before }): Promise<Message[]> =>
      unwrap(
        await api.messages.get({
          query: { phoneId, peer, ...(before ? { before } : {}) },
        }),
      ),
    initialPageParam: undefined as string | undefined,
    // An empty page is the end.
    getNextPageParam: (page) => page.at(-1)?.id,
  });
