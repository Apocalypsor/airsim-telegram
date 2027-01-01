import { usePageVisible } from "@page/hooks/use-page-visible";
import { useThreadsQuery } from "@page/hooks/use-threads-query";
import { api } from "@page/lib/api";
import { clearUnread } from "@page/lib/cache";
import { useQueryClient } from "@tanstack/react-query";
import { useEffect } from "react";

/** What is on screen counts as read, including messages arriving meanwhile. */
export const useMarkRead = (phoneId: string, peer: string) => {
  const client = useQueryClient();
  const visible = usePageVisible();
  const { data } = useThreadsQuery();
  const unread =
    data?.find((thread) => thread.phoneId === phoneId && thread.peer === peer)
      ?.unread ?? 0;

  useEffect(() => {
    if (!visible || unread === 0) return;
    clearUnread(client, phoneId, peer);
    // If this fails, the count returns with the next refresh and is sent again.
    void api.threads.read.post({ phoneId, peer });
  }, [client, visible, unread, phoneId, peer]);
};
