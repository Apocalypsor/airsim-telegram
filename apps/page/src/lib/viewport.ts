/** A keyboard is taller than anything else that changes the height. */
const KEYBOARD_PX = 150;

/**
 * Fits the page into what is really visible. iOS lays the keyboard over the
 * page instead of resizing it, which would hide the message being written.
 */
export const followViewport = () => {
  const viewport = window.visualViewport;
  if (!viewport) return;

  const apply = () => {
    const { style } = document.documentElement;
    const keyboard = window.innerHeight - viewport.height > KEYBOARD_PX;
    style.setProperty("--viewport-height", `${viewport.height}px`);
    style.setProperty("--viewport-top", `${viewport.offsetTop}px`);
    // The home indicator is under the keyboard, so there is nothing to avoid.
    if (keyboard) style.setProperty("--safe-bottom", "0px");
    else style.removeProperty("--safe-bottom");
  };

  apply();
  viewport.addEventListener("resize", apply);
  viewport.addEventListener("scroll", apply);
};
