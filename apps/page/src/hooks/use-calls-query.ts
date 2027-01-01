import { api, unwrap } from "@page/lib/api";
import { keys } from "@page/lib/cache";
import type { Call } from "@server/types";
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";

export const useCallsQuery = () =>
  useInfiniteQuery({
    queryKey: keys.calls,
    queryFn: async ({ pageParam: before }): Promise<Call[]> =>
      unwrap(await api.calls.get({ query: before ? { before } : {} })),
    initialPageParam: undefined as string | undefined,
    // An empty page is the end.
    getNextPageParam: (page) => page.at(-1)?.id,
  });

/** On a dead connection a request would otherwise hang for minutes. */
const TIMEOUT_MS = 8000;

const limited = () => ({ fetch: { signal: AbortSignal.timeout(TIMEOUT_MS) } });

export const fetchCall = async (id: string): Promise<Call> =>
  unwrap(await api.calls({ id }).get(limited()));

/** Safe to repeat: the same ID never dials twice. */
export const placeCall = async (
  request: Parameters<typeof api.calls.post>[0],
): Promise<Call> => unwrap(await api.calls.post(request, limited()));

export const useCallQuery = (id: string) =>
  useQuery({ queryKey: keys.call(id), queryFn: () => fetchCall(id) });
