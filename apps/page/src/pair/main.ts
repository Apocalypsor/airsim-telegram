import { pairingLink } from "@page/pair/link";

/** Opening an app hides the page; staying visible means nothing opened. */
const OPEN_TIMEOUT_MS = 1500;

const element = (id: string) => document.getElementById(id) as HTMLElement;

const show = () => {
  const link = pairingLink(window.location);
  element("valid").hidden = !link;
  element("invalid").hidden = Boolean(link);
  if (!link) return;

  element("server").textContent = link.server;
  element("code").textContent = link.code;
  element("open").setAttribute("href", link.app);
};

element("open").addEventListener("click", () => {
  setTimeout(() => {
    element("missing").hidden = document.hidden;
  }, OPEN_TIMEOUT_MS);
});

window.addEventListener("hashchange", show);
show();
