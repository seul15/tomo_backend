ALTER TABLE `notifications`
  ADD CONSTRAINT `uk_notifications_user_todo_schedule` UNIQUE (`users_id`, `todo_id`, `scheduled_for`),
  ADD INDEX `idx_notifications_user_created` (`users_id`, `created_at`, `notification_id`),
  ADD INDEX `idx_notifications_expires` (`expires_at`);

ALTER TABLE `todos`
  ADD COLUMN `reminder_activated_at` DATETIME(6) NULL COMMENT '유효한 예약 활성화 일시' AFTER `reminder_at`,
  ADD INDEX `idx_todos_reminder` (`reminder_at`, `todo_id`);

SET @notification_cutoff = UTC_TIMESTAMP(6);
UPDATE `todos`
SET `reminder_activated_at` = @notification_cutoff
WHERE `reminder_at` > @notification_cutoff
  AND `completed_at` IS NULL AND `deleted_at` IS NULL;

INSERT INTO `notification_settings` (`users_id`, `todo_enabled_yn`, `updated_at`)
SELECT u.`users_id`, '1', @notification_cutoff
FROM `users` u
LEFT JOIN `notification_settings` s ON s.`users_id` = u.`users_id`
WHERE u.`account_status` IN ('ACTIVE', 'BAN') AND s.`users_id` IS NULL;
