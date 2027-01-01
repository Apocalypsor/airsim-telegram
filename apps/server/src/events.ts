import type { Call, Message, Phone } from "@server/types";

interface EventMap {
  phone: [phone: Phone];
  phonePaired: [phone: Phone];
  phoneRemoved: [id: string];
  /** `silent` marks an old SMS that only now reached the server. */
  message: [message: Message, silent: boolean];
  call: [call: Call];
  /** The phone never confirmed a hang-up; it may still be in the call. */
  hangupUnconfirmed: [call: Call];
}

type Listener<K extends keyof EventMap> = (...args: EventMap[K]) => void;

/** Connects the services to the Mini App sockets and the Telegram bot. */
export class Events {
  private readonly listeners = new Map<keyof EventMap, Set<unknown>>();

  on<K extends keyof EventMap>(name: K, listener: Listener<K>) {
    const listeners = this.listeners.get(name) ?? new Set();
    this.listeners.set(name, listeners.add(listener));
  }

  emit<K extends keyof EventMap>(name: K, ...args: EventMap[K]) {
    for (const listener of this.listeners.get(name) ?? [])
      (listener as Listener<K>)(...args);
  }
}
