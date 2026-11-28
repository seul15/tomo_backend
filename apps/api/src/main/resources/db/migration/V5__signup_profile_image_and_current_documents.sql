ALTER TABLE `users`
  ADD COLUMN `profile_image_public_id` VARCHAR(255) NULL COMMENT 'Cloudinary 프로필 업로드 식별자';

ALTER TABLE `document_versions`
  ADD COLUMN `is_current` BOOLEAN NOT NULL DEFAULT FALSE COMMENT '가입 시 현재 적용하는 승인 문서 여부';

UPDATE `document_versions` d
JOIN (
  SELECT `document_type`, MAX(`document_versions_id`) AS `selected_id`
  FROM `document_versions`
  WHERE `publication_status` = 'APPROVED'
  GROUP BY `document_type`
) selected ON d.`document_versions_id` = selected.`selected_id`
SET d.`is_current` = TRUE;

CREATE UNIQUE INDEX `uq_document_versions_current_type`
ON `document_versions`
  ((CASE WHEN `is_current` = 1 THEN CAST(`document_type` AS CHAR(32)) ELSE NULL END));

ALTER TABLE `document_versions`
  ADD CONSTRAINT `chk_document_versions_current_approved`
  CHECK (`is_current` = 0 OR `publication_status` = 'APPROVED');
