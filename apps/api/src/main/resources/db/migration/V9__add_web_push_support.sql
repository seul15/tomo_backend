ALTER TABLE `notification_settings`
  ADD COLUMN `push_enabled_at` DATETIME(6) NULL COMMENT '브라우저 푸시 활성화 일시(미사용 NULL)';

ALTER TABLE `login_sessions`
  ADD COLUMN `push_fid` VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Firebase 설치 ID',
  ADD COLUMN `push_registration_updated_at` DATETIME(6) NULL COMMENT '푸시 등록 변경 및 갱신 버전',
  ADD CONSTRAINT `uk_login_sessions_push_fid` UNIQUE (`push_fid`),
  ADD CONSTRAINT `chk_login_sessions_push_registration`
    CHECK (`push_fid` IS NULL OR `push_registration_updated_at` IS NOT NULL);
