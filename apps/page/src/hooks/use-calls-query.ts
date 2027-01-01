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

export const fetchCall = async (id: string): Promise<Call> =>
  unwrap(await api.calls({ id }).get());

export const useCallQuery = (id: string) =>
  useQuery({ queryKey: keys.call(id), queryFn: () => fetchCall(id) });
