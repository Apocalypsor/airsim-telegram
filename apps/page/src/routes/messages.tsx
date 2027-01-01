import { ThreadList } from "@page/modules/messages/thread-list";
import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/messages")({ component: ThreadList });
