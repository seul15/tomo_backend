ALTER TABLE `notifications`
    ADD CONSTRAINT `uk_notifications_user_todo_schedule` UNIQUE (`users_id`, `todo_id`, `scheduled_for`),
  ADD INDEX `idx_notifications_user_created` (`users_id`, `created_at`, `notification_id`),
  ADD INDEX `idx_notifications_expires` (`expires_at`);

ALTER TABLE `todos`
    ADD COLUMN `reminder_activated_at` DATETIME(6) NULL COMMENT '유효한 예약 활성화 일시' AFTER `reminder_at`,
  ADD INDEX `idx_todos_reminder` (`reminder_at`, `todo_id`);

ALTER TABLE `notification_settings`
    ADD COLUMN `push_enabled_at` DATETIME(6) NULL COMMENT '브라우저 푸시 활성화 일시(미사용 NULL)';

ALTER TABLE `login_sessions`
    ADD COLUMN `push_fid` VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Firebase 설치 ID',
  ADD COLUMN `push_registration_updated_at` DATETIME(6) NULL COMMENT '푸시 등록 변경 및 갱신 버전',
  ADD CONSTRAINT `uk_login_sessions_push_fid` UNIQUE (`push_fid`),
  ADD CONSTRAINT `chk_login_sessions_push_registration`
    CHECK (`push_fid` IS NULL OR `push_registration_updated_at` IS NOT NULL);
