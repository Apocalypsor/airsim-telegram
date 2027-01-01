import { Button } from "@page/components/ui/button";
import {
  Empty,
  EmptyContent,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@page/components/ui/empty";
import { Smartphone } from "lucide-react";

interface FullPageNoticeProps {
  title: string;
  description: string;
  action?: { label: string; run: () => void };
}

/** Shown instead of the app when it cannot be used at all. */
export const FullPageNotice = ({
  title,
  description,
  action,
}: FullPageNoticeProps) => (
  <main className="flex h-full p-6">
    <Empty>
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Smartphone />
        </EmptyMedia>
        <EmptyTitle role="heading" aria-level={1}>
          {title}
        </EmptyTitle>
        <EmptyDescription>{description}</EmptyDescription>
      </EmptyHeader>
      {action && (
        <EmptyContent>
          <Button onClick={action.run}>{action.label}</Button>
        </EmptyContent>
      )}
    </Empty>
  </main>
);
