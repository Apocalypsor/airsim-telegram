import { CallScreen } from "@page/modules/calls/call-screen";
import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/call/$id")({
  component: () => {
    const { id } = Route.useParams();
    return <CallScreen key={id} id={id} />;
  },
});
