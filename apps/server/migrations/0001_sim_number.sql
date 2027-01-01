ALTER TABLE `calls` ADD `sim_number` text DEFAULT '' NOT NULL;--> statement-breakpoint
ALTER TABLE `messages` ADD `sim_number` text DEFAULT '' NOT NULL;--> statement-breakpoint
-- What is already stored went through the SIM cards the phones have now.
UPDATE `calls` SET `sim_number` = coalesce((
	SELECT max(json_extract(`sim`.`value`, '$.number'))
	FROM `phones`, json_each(`phones`.`sims`) AS `sim`
	WHERE `phones`.`id` = `calls`.`phone_id`
		AND `calls`.`sim` IN ('', 'SIM ' || (json_extract(`sim`.`value`, '$.slot') + 1))
	HAVING count(*) = 1
), '');--> statement-breakpoint
UPDATE `messages` SET `sim_number` = coalesce((
	SELECT max(json_extract(`sim`.`value`, '$.number'))
	FROM `phones`, json_each(`phones`.`sims`) AS `sim`
	WHERE `phones`.`id` = `messages`.`phone_id`
		AND `messages`.`sim` IN ('', 'SIM ' || (json_extract(`sim`.`value`, '$.slot') + 1))
	HAVING count(*) = 1
), '');
