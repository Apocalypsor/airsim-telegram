import { NoPhoneState } from "@page/components/page-state";
import { Screen } from "@page/components/screen";
import { Button } from "@page/components/ui/button";
import { useSessionQuery } from "@page/hooks/use-session-query";
import { DialPad } from "@page/modules/calls/dial-pad";
import { Recents } from "@page/modules/calls/recents";
import { useNavigate } from "@tanstack/react-router";
import { Grip, History, Phone } from "lucide-react";

interface CallsScreenProps {
  view?: "dial";
  phone?: string;
  sim?: string;
  number?: string;
}

export const CallsScreen = ({
  view,
  phone = "",
  sim = "",
  number = "",
}: CallsScreenProps) => {
  const navigate = useNavigate();
  const { data } = useSessionQuery();

  const show = (next: "dial" | "recent") =>
    navigate({
      to: "/calls",
      search: next === "dial" ? { view: "dial" } : {},
      replace: true,
    });

  const content = () => {
    if (data?.phones.length === 0) return <NoPhoneState icon={Phone} />;
    if (view !== "dial") return <Recents />;
    return (
      data && (
        // A new link from the chat starts with its own number.
        <DialPad
          key={`${phone}|${sim}|${number}`}
          phones={data.phones}
          phoneId={phone}
          sim={sim}
          initialNumber={number}
        />
      )
    );
  };

  return (
    <Screen
      title="电话"
      actions={
        view === "dial" ? (
          <Button
            variant="ghost"
            className="text-primary"
            onClick={() => show("recent")}
          >
            <History />
            最近通话
          </Button>
        ) : (
          <Button
            variant="ghost"
            className="text-primary"
            onClick={() => show("dial")}
          >
            <Grip />
            拨号键盘
          </Button>
        )
      }
    >
      {content()}
    </Screen>
  );
};
