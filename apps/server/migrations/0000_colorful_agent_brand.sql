CREATE TABLE `calls` (
	`id` text PRIMARY KEY NOT NULL,
	`phone_id` text NOT NULL,
	`agent_call_id` text NOT NULL,
	`generation` integer NOT NULL,
	`secret_hash` text NOT NULL,
	`direction` text NOT NULL,
	`number` text NOT NULL,
	`name` text NOT NULL,
	`sim` text NOT NULL,
	`phase` text NOT NULL,
	`answered_on` text,
	`outcome` text,
	`error` text,
	`at` integer NOT NULL,
	`answered_at` integer,
	`ended_at` integer,
	`unconfirmed` text,
	`telegram_message` text,
	FOREIGN KEY (`phone_id`) REFERENCES `phones`(`id`) ON UPDATE no action ON DELETE no action
);
--> statement-breakpoint
CREATE INDEX `calls_at` ON `calls` (`at`);--> statement-breakpoint
CREATE TABLE `messages` (
	`id` text PRIMARY KEY NOT NULL,
	`phone_id` text NOT NULL,
	`delivery_id` text,
	`peer` text NOT NULL,
	`name` text NOT NULL,
	`direction` text NOT NULL,
	`body` text NOT NULL,
	`sim` text NOT NULL,
	`sim_id` text,
	`status` text NOT NULL,
	`error` text,
	`unread` integer NOT NULL,
	`at` integer NOT NULL,
	`telegram_message` text,
	FOREIGN KEY (`phone_id`) REFERENCES `phones`(`id`) ON UPDATE no action ON DELETE no action
);
--> statement-breakpoint
CREATE UNIQUE INDEX `messages_delivery` ON `messages` (`phone_id`,`delivery_id`);--> statement-breakpoint
CREATE INDEX `messages_thread` ON `messages` (`phone_id`,`peer`,`at`);--> statement-breakpoint
CREATE INDEX `messages_telegram` ON `messages` (`telegram_message`);--> statement-breakpoint
CREATE TABLE `phones` (
	`id` text PRIMARY KEY NOT NULL,
	`agent_id` text NOT NULL,
	`secret_hash` text NOT NULL,
	`name` text NOT NULL,
	`model` text NOT NULL,
	`battery` text,
	`sims` text NOT NULL,
	`last_seen_at` integer,
	`paired_at` integer NOT NULL,
	`removed_at` integer
);
--> statement-breakpoint
CREATE UNIQUE INDEX `phones_agent_id_unique` ON `phones` (`agent_id`);