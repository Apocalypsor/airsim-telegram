import type { AppDatabase } from "@server/db/client";
import { groups, type TopicRow, topics } from "@server/db/schema";
import type { PhoneService } from "@server/phones/service";
import { log } from "@server/utils/log";
import { matchPeer } from "@server/utils/number";
import { and, eq } from "drizzle-orm";
import { type Api, GrammyError } from "grammy";

/** What keeps the group from being used; only the owner can fix it. */
export type TopicProblem = "forum" | "rights" | "members" | "app";

export interface Conversation {
  phoneId: string;
  /** As the phone reported it; an empty string for a withheld number. */
  peer: string;
  name: string;
  sim: string;
}

export interface Topic {
  chat: number;
  thread: number;
}

const MAX_TITLE = 128;
/** The owner and the bot. */
const MEMBERS = 2;

/**
 * A group of the owner in which every conversation has a topic of its own.
 * Without one, or while it cannot be used, everything stays in the private chat.
 */
export class Topics {
  private linked: { id: number; problem: TopicProblem | null } | null;
  /** One at a time, so that an SMS and a call never make a topic each. */
  private making: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly db: AppDatabase["orm"],
    private readonly phones: PhoneService,
    private readonly api: Api,
    private readonly ownerId: number,
  ) {
    const row = db.select().from(groups).get();
    this.linked = row ? { id: row.id, problem: null } : null;
  }

  get group() {
    return this.linked;
  }

  get usable() {
    return this.linked !== null && this.linked.problem === null;
  }

  /** Looks at the group again, or at another one the owner wants to use. */
  async check(id = this.linked?.id) {
    if (id === undefined) return;
    const finding = await this.inspect(id);
    const current = this.linked?.id === id;

    if (finding === "gone") {
      if (current) this.link(null);
      return;
    }
    // A group that works is not given up for one that does not.
    if (!current && this.usable && finding) return;
    this.link({ id, problem: finding });
  }

  /**
   * Hands the topic of the conversation to `send`. Returns null when there is
   * no group to use.
   */
  async use<T>(
    conversation: Conversation,
    send: (topic: Topic) => Promise<T>,
  ): Promise<T | null> {
    // Again with a new topic when the owner has deleted the old one.
    for (let attempt = 0; attempt < 2; attempt++) {
      const topic = await this.open(conversation);
      if (!topic) return null;
      try {
        return await send(topic);
      } catch (error) {
        if (!isDeleted(error)) throw error;
        this.db.delete(topics).where(isTopic(topic.chat, topic.thread)).run();
      }
    }
    return null;
  }

  /** Whose topic this is, and the SIM it last went through. */
  at(chat: number, thread: number | undefined) {
    if (thread === undefined) return undefined;
    return this.db.select().from(topics).where(isTopic(chat, thread)).get();
  }

  private async open(conversation: Conversation): Promise<Topic | null> {
    const { linked } = this;
    if (!linked || linked.problem) return null;

    const known = this.find(linked.id, conversation);
    if (known) {
      await this.follow(known, conversation);
      return { chat: linked.id, thread: known.threadId };
    }

    const made = this.making.then(
      () =>
        this.find(linked.id, conversation) ??
        this.make(linked.id, conversation),
    );
    this.making = made.catch(() => {});
    return { chat: linked.id, thread: (await made).threadId };
  }

  private find(groupId: number, { phoneId, peer }: Conversation) {
    const rows = this.db
      .select()
      .from(topics)
      .where(and(eq(topics.groupId, groupId), eq(topics.phoneId, phoneId)))
      .all();
    const known = matchPeer(
      peer,
      rows.map((row) => row.peer),
    );
    return rows.find((row) => row.peer === known);
  }

  private async make(groupId: number, conversation: Conversation) {
    const { phoneId, peer, sim } = conversation;
    const title = this.titleOf(conversation);
    const made = await this.api.createForumTopic(groupId, title);
    return this.db
      .insert(topics)
      .values({
        groupId,
        threadId: made.message_thread_id,
        phoneId,
        peer: matchPeer(peer, []),
        title,
        sim,
      })
      .returning()
      .get();
  }

  /** Keeps up with a contact that got a name and with the SIM in use. */
  private async follow(row: TopicRow, conversation: Conversation) {
    const { groupId, threadId } = row;
    const title = conversation.name ? this.titleOf(conversation) : row.title;
    const sim = conversation.sim || row.sim;
    if (title === row.title && sim === row.sim) return;

    this.db
      .update(topics)
      .set({ title, sim })
      .where(isTopic(groupId, threadId))
      .run();
    if (title === row.title) return;
    // The message matters more than the title above it.
    await this.api
      .editForumTopic(groupId, threadId, { name: title })
      .catch(() => log("topic_rename_failed"));
  }

  /** With several phones the same person can have a topic for each. */
  private titleOf({ phoneId, peer, name }: Conversation) {
    const phones = this.phones.list();
    const phone = phones.find(({ id }) => id === phoneId);
    return [name || peer || "未知号码", phones.length > 1 && phone?.name]
      .filter(Boolean)
      .join(" · ")
      .slice(0, MAX_TITLE);
  }

  private link(linked: Topics["linked"]) {
    this.linked = linked;
    log("topics_group", { state: linked ? (linked.problem ?? "ok") : "none" });
    // A group is only worth remembering once it has worked.
    if (linked?.problem) return;
    this.db.transaction((tx) => {
      tx.delete(groups).run();
      if (linked) tx.insert(groups).values({ id: linked.id }).run();
    });
  }

  private async inspect(id: number): Promise<TopicProblem | "gone" | null> {
    try {
      const self = await this.api.getMe();
      const chat = await this.api.getChat(id);
      const member = await this.api.getChatMember(id, self.id);

      if (member.status === "left" || member.status === "kicked") return "gone";
      if (!chat.is_forum) return "forum";
      if (member.status !== "administrator" || !member.can_manage_topics)
        return "rights";
      // The two that are left could also be the bot and somebody else.
      const owner = await this.api.getChatMember(id, this.ownerId);
      if (
        owner.status === "left" ||
        owner.status === "kicked" ||
        (await this.api.getChatMemberCount(id)) > MEMBERS
      )
        return "members";
      return self.has_main_web_app ? null : "app";
    } catch (error) {
      if (
        error instanceof GrammyError &&
        (error.error_code === 400 || error.error_code === 403)
      )
        return "gone";
      throw error;
    }
  }
}

const isTopic = (groupId: number, threadId: number) =>
  and(eq(topics.groupId, groupId), eq(topics.threadId, threadId));

const isDeleted = (error: unknown) =>
  error instanceof GrammyError &&
  /thread not found|TOPIC_DELETED/i.test(error.description);
