import { PhoneList } from "@page/modules/phones/phone-list";
import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/phones")({
  validateSearch: (search: Record<string, unknown>): { bind?: true } =>
    search.bind ? { bind: true } : {},
  component: () => <PhoneList binding={Route.useSearch().bind === true} />,
});
