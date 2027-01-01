import { NewMessage } from "@page/modules/messages/new-message";
import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/new")({ component: NewMessage });
