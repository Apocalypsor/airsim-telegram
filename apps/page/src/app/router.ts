import { RouteError } from "@page/components/page-state";
import { consumeLaunch } from "@page/lib/launch";
import { routeTree } from "@page/routeTree.gen";
import { createHashHistory, createRouter } from "@tanstack/react-router";

// Has to happen before the history reads the address.
consumeLaunch();

export const router = createRouter({
  routeTree,
  // The server only knows `/`; the rest of the address stays in the page.
  history: createHashHistory(),
  defaultErrorComponent: RouteError,
});

declare module "@tanstack/react-router" {
  interface Register {
    router: typeof router;
  }
}
