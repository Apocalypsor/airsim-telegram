import { CallsScreen } from "@page/modules/calls/calls-screen";
import { createFileRoute } from "@tanstack/react-router";

interface CallsSearch {
  view?: "dial";
  /** Fill in the dial pad; calling still takes a tap. */
  phone?: string;
  sim?: string;
  number?: string;
}

export const Route = createFileRoute("/calls")({
  validateSearch: ({ view, phone, sim, number }: Record<string, unknown>) => {
    const search: CallsSearch = {};
    if (view === "dial") search.view = view;
    if (phone) search.phone = String(phone);
    if (sim) search.sim = String(sim);
    if (number) search.number = String(number);
    return search;
  },
  component: () => <CallsScreen {...Route.useSearch()} />,
});
