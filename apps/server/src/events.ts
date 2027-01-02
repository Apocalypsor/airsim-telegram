import type { Trouble } from "@server/caller/protocol";
import type { Call, Message, Phone } from "@server/types";

interface EventMap {
  phone: [phone: Phone];
  phonePaired: [phone: Phone];
  phoneRemoved: [id: string];
  /** Out of reach for so long that it will probably not recover by itself. */
  phoneLost: [phone: Phone, awayMs: number];
  /** Only after `phoneLost`. */
  phoneBack: [phone: Phone, awayMs: number];
  message: [message: Message];
  call: [call: Call];
  /** The phone never confirmed a hang-up; it may still be in the call. */
  hangupUnconfirmed: [call: Call];
  /** The call goes on, but the owner has to come back for it. */
  callerFailed: [call: Call, message: string];
  callerTrouble: [trouble: Trouble];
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
