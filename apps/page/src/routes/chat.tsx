import { Conversation } from "@page/modules/messages/conversation";
import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/chat")({
  validateSearch: (search: Record<string, unknown>) => ({
    phone: String(search.phone ?? ""),
    peer: String(search.peer ?? ""),
  }),
  component: () => {
    const { phone, peer } = Route.useSearch();
    return (
      <Conversation key={`${phone}|${peer}`} phoneId={phone} peer={peer} />
    );
  },
});
