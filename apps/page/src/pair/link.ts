/** What the QR code carries, or null when the address is incomplete. */
export const pairingLink = ({ hash, host, origin }: Location) => {
  const code = hash.slice(1);
  if (!/^\d{8}$/.test(code)) return null;

  const query = new URLSearchParams({ server: origin, code });
  return {
    server: host,
    code: `${code.slice(0, 4)} ${code.slice(4)}`,
    app: `airsim-telegram://pair?${query}`,
  };
};
