import { Button } from "@page/components/ui/button";
import {
  Empty,
  EmptyContent,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@page/components/ui/empty";
import { Skeleton } from "@page/components/ui/skeleton";
import type { ErrorComponentProps } from "@tanstack/react-router";
import { useNavigate } from "@tanstack/react-router";
import { CircleAlert, Link2, type LucideIcon } from "lucide-react";
import type { ReactNode } from "react";

interface EmptyStateProps {
  icon: LucideIcon;
  title: string;
  description?: string;
  children?: ReactNode;
}

export const EmptyState = ({
  icon: Icon,
  title,
  description,
  children,
}: EmptyStateProps) => (
  <Empty>
    <EmptyHeader>
      <EmptyMedia variant="icon">
        <Icon />
      </EmptyMedia>
      <EmptyTitle>{title}</EmptyTitle>
      {description && <EmptyDescription>{description}</EmptyDescription>}
    </EmptyHeader>
    {children && <EmptyContent>{children}</EmptyContent>}
  </Empty>
);

/** Every screen is useless without a phone, so they all lead to binding one. */
export const NoPhoneState = ({ icon }: { icon: LucideIcon }) => {
  const navigate = useNavigate();

  return (
    <EmptyState
      icon={icon}
      title="还没有绑定手机"
      description="绑定插着 SIM 卡的安卓手机后，就能在这里收发短信、接打电话。"
    >
      <Button
        onClick={() => navigate({ to: "/phones", search: { bind: true } })}
      >
        <Link2 />
        绑定手机
      </Button>
    </EmptyState>
  );
};

export const ErrorState = ({
  error,
  onRetry,
}: {
  error: Error;
  onRetry: () => void;
}) => (
  <EmptyState
    icon={CircleAlert}
    title="暂时无法加载"
    description={error.message}
  >
    <Button variant="secondary" onClick={onRetry}>
      重试
    </Button>
  </EmptyState>
);

export const RouteError = ({ reset }: ErrorComponentProps) => (
  <ErrorState error={new Error("页面出错了，请重试")} onRetry={reset} />
);

const ROWS = ["a", "b", "c", "d", "e", "f"];

/** Has the size of a list row, so nothing moves when the content arrives. */
export const ListSkeleton = () => (
  <div aria-hidden="true">
    {ROWS.map((row) => (
      <div key={row} className="flex h-19 flex-col justify-center gap-2.5 px-5">
        <div className="flex justify-between">
          <Skeleton className="h-4 w-32" />
          <Skeleton className="h-3.5 w-10" />
        </div>
        <Skeleton className="h-3.5 w-3/5" />
      </div>
    ))}
  </div>
);
