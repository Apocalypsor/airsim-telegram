import { telegram } from "@page/lib/telegram";
import { toast } from "sonner";

/** Copies and says so. */
export const copyText = async (text: string, done = "已复制") => {
  try {
    await navigator.clipboard.writeText(text).catch(() => copySelection(text));
    telegram.feedback("success");
    toast.success(done);
  } catch {
    toast.error("没能复制，请长按文字手动复制");
  }
};

/** For webviews that refuse the clipboard interface. */
const copySelection = (text: string) => {
  const input = document.createElement("textarea");
  input.value = text;
  input.readOnly = true;
  input.style.cssText = "position:fixed;top:0;opacity:0";
  document.body.append(input);

  try {
    input.select();
    if (!document.execCommand("copy")) throw new Error("copy refused");
  } finally {
    input.remove();
  }
};
