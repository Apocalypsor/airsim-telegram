import {
  ErrorState,
  ListSkeleton,
  NoPhoneState,
} from "@page/components/page-state";
import { Screen } from "@page/components/screen";
import { Button } from "@page/components/ui/button";
import { useSessionQuery } from "@page/hooks/use-session-query";
import { PairingSheet } from "@page/modules/phones/pairing-sheet";
import { PhoneCard } from "@page/modules/phones/phone-card";
import { useNavigate } from "@tanstack/react-router";
import { Plus, Smartphone } from "lucide-react";

export const PhoneList = ({ binding }: { binding: boolean }) => {
  const navigate = useNavigate();
  const { data, error, refetch } = useSessionQuery();

  const setBinding = (bind: boolean) =>
    navigate({
      to: "/phones",
      search: bind ? { bind: true } : {},
      replace: !bind,
    });

  return (
    <Screen
      title="手机"
      actions={
        data &&
        data.phones.length > 0 && (
          <Button
            variant="ghost"
            className="text-primary"
            onClick={() => setBinding(true)}
          >
            <Plus />
            绑定手机
          </Button>
        )
      }
    >
      {data ? (
        data.phones.length > 0 ? (
          <ul className="flex flex-col gap-3 px-4 pt-1 pb-6">
            {data.phones.map((phone) => (
              <li key={phone.id}>
                <PhoneCard phone={phone} />
              </li>
            ))}
          </ul>
        ) : (
          <NoPhoneState icon={Smartphone} />
        )
      ) : error ? (
        <ErrorState error={error} onRetry={() => void refetch()} />
      ) : (
        <ListSkeleton />
      )}
      {data && (
        <PairingSheet
          open={binding}
          phones={data.phones}
          onClose={() => setBinding(false)}
        />
      )}
    </Screen>
  );
};
