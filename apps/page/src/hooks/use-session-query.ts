import { api, unwrap } from "@page/lib/api";
import { keys, type Session } from "@page/lib/cache";
import type { Phone } from "@server/types";
import { useQuery } from "@tanstack/react-query";

export const useSessionQuery = () =>
  useQuery({
    queryKey: keys.session,
    queryFn: async (): Promise<Session> => unwrap(await api.session.get()),
  });

const NO_PHONES: Phone[] = [];

export const usePhones = () => useSessionQuery().data?.phones ?? NO_PHONES;
