CREATE TABLE `groups` (
	`id` integer PRIMARY KEY NOT NULL
);
--> statement-breakpoint
CREATE TABLE `topics` (
	`group_id` integer NOT NULL,
	`thread_id` integer NOT NULL,
	`phone_id` text NOT NULL,
	`peer` text NOT NULL,
	`title` text NOT NULL,
	`sim` text NOT NULL,
	PRIMARY KEY(`group_id`, `thread_id`),
	FOREIGN KEY (`phone_id`) REFERENCES `phones`(`id`) ON UPDATE no action ON DELETE no action
);
--> statement-breakpoint
CREATE UNIQUE INDEX `topics_conversation` ON `topics` (`group_id`,`phone_id`,`peer`);