import {
  NativeSelect,
  NativeSelectOption,
} from "@page/components/ui/native-select";
import type { Line } from "@page/lib/lines";
import { useId } from "react";

interface LinePickerProps {
  label: string;
  lines: Line[];
  line: Line | undefined;
  onChoose: (key: string) => void;
  className?: string;
}

/** Chooses the phone and SIM. Disappears when there is nothing to choose. */
export const LinePicker = ({
  label,
  lines,
  line,
  onChoose,
  className,
}: LinePickerProps) => {
  const id = useId();
  if (lines.length < 2) return null;

  return (
    <div className={className}>
      <label htmlFor={id} className="sr-only">
        {label}
      </label>
      <NativeSelect
        id={id}
        className="w-full"
        value={line?.key}
        onChange={(event) => onChoose(event.target.value)}
      >
        {lines.map(({ key, label, phone }) => (
          <NativeSelectOption key={key} value={key}>
            {phone.online ? label : `${label}（不在线）`}
          </NativeSelectOption>
        ))}
      </NativeSelect>
    </div>
  );
};
