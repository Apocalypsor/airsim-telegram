import { Layout } from "@page/app/layout";
import { createRootRoute, Navigate } from "@tanstack/react-router";

export const Route = createRootRoute({
  component: Layout,
  notFoundComponent: () => <Navigate to="/messages" replace />,
});
