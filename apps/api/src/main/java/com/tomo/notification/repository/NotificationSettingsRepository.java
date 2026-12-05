package com.tomo.notification.repository;

import com.tomo.notification.entity.NotificationSettings;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 알림 수신 설정 저장소. */
public interface NotificationSettingsRepository
    extends JpaRepository<NotificationSettings, String> {
  /**
   * 실제 설정이 변경된 경우에만 저장한다.
   *
   * @param userId 사용자 ID
   * @param enabled DB 설정값
   * @param now UTC 변경 시각
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update NotificationSettings s set s.todoEnabledYn = :enabled, s.updatedAt = :now "
          + "where s.userId = :userId and s.todoEnabledYn <> :enabled")
  int updateEnabled(
      @Param("userId") String userId,
      @Param("enabled") String enabled,
      @Param("now") LocalDateTime now);

  /**
   * 탈퇴 회원의 수신 설정을 삭제한다.
   *
   * @param userId 사용자 ID
   * @return 삭제 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from NotificationSettings s where s.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);
}
