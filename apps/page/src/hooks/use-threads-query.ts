import { api, unwrap } from "@page/lib/api";
import { keys } from "@page/lib/cache";
import { useQuery } from "@tanstack/react-query";

export const useThreadsQuery = () =>
  useQuery({
    queryKey: keys.threads,
    queryFn: async () => unwrap(await api.threads.get()),
  });
