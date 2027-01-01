import { mkdirSync } from "node:fs";
import { join } from "node:path";
import { $, type Socket } from "bun";

/** A throwaway certificate authority and a `localhost` certificate from it. */
export const createCertificates = async (directory: string) => {
  mkdirSync(directory, { recursive: true });
  const file = (name: string) => join(directory, name);

  await $`openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=AirSIM Telegram E2E" -addext basicConstraints=critical,CA:TRUE -addext keyUsage=critical,keyCertSign -keyout ${file("ca.key")} -out ${file("ca.pem")}`.quiet();
  await $`openssl req -newkey rsa:2048 -nodes -subj "/CN=localhost" -keyout ${file("server.key")} -out ${file("server.csr")}`.quiet();
  await Bun.write(
    file("server.ext"),
    "subjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\n",
  );
  await $`openssl x509 -req -days 2 -in ${file("server.csr")} -CA ${file("ca.pem")} -CAkey ${file("ca.key")} -CAcreateserial -extfile ${file("server.ext")} -out ${file("server.pem")}`.quiet();

  return {
    ca: file("ca.pem"),
    certificate: file("server.pem"),
    key: file("server.key"),
  };
};

interface Link {
  peer?: Socket<Link>;
  queue: Uint8Array[];
}

/**
 * Terminates TLS in front of the server, like the reverse proxy does in
 * production. `cut` drops every connection and refuses new ones, which is what
 * both ends see when the network goes away.
 */
export const startTlsProxy = (
  options: { certificate: string; key: string },
  target: () => number,
) => {
  const open = new Set<Socket<Link>>();
  let down = false;

  const forward = (socket: Socket<Link>) => {
    const { peer, queue } = socket.data;
    if (!peer) return;
    for (let chunk = queue[0]; chunk; chunk = queue[0]) {
      const written = peer.write(chunk);
      if (written < chunk.byteLength) {
        queue[0] = chunk.subarray(Math.max(0, written));
        return;
      }
      queue.shift();
    }
  };
  const close = (socket: Socket<Link>) => {
    open.delete(socket);
    socket.data.peer?.end();
  };
  const handlers = {
    data(socket: Socket<Link>, chunk: Uint8Array) {
      socket.data.queue.push(new Uint8Array(chunk));
      forward(socket);
    },
    drain(socket: Socket<Link>) {
      if (socket.data.peer) forward(socket.data.peer);
    },
    close,
    error: close,
  };

  const server = Bun.listen<Link>({
    hostname: "127.0.0.1",
    port: 0,
    tls: { cert: Bun.file(options.certificate), key: Bun.file(options.key) },
    socket: {
      ...handlers,
      async open(socket) {
        socket.data = { queue: [] };
        if (down) return void socket.terminate();
        open.add(socket);
        try {
          const peer = await Bun.connect<Link>({
            hostname: "127.0.0.1",
            port: target(),
            data: { peer: socket, queue: [] },
            socket: handlers,
          });
          socket.data.peer = peer;
          forward(socket);
        } catch {
          socket.terminate();
        }
      },
    },
  });

  return {
    port: server.port,
    cut() {
      down = true;
      for (const socket of open) socket.terminate();
      open.clear();
    },
    restore() {
      down = false;
    },
    stop: () => server.stop(true),
  };
};
