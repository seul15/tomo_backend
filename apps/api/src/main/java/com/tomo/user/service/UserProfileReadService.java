package com.tomo.user.service;

import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import com.tomo.user.service.model.SocialIdentityDetails;
import com.tomo.user.service.model.UserProfileDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 프로필 표시용 데이터를 동일한 읽기 트랜잭션에서 조회한다. */
@Service
public class UserProfileReadService {
  private final UserProfileQueryService profiles;
  private final SocialIdentityQueryService identities;
  private final NotificationSettingsAccessService notifications;

  UserProfileReadService(
      UserProfileQueryService profiles,
      SocialIdentityQueryService identities,
      NotificationSettingsAccessService notifications) {
    this.profiles = profiles;
    this.identities = identities;
    this.notifications = notifications;
  }

  /**
   * 계정 상태와 연결 정보를 조회하고 외부 서명 전에 트랜잭션을 종료한다.
   *
   * @param userId 인증된 사용자 ID
   * @return 프로필 표시용 데이터
   */
  @Transactional(readOnly = true)
  public Snapshot read(String userId) {
    return new Snapshot(
        profiles.getActiveUserProfile(userId),
        identities.getProfileDetailsByUserId(userId),
        notifications.getSettings(userId));
  }

  /**
   * 동일 시점의 계정과 알림 수신 정보.
   *
   * @param profile 회원 프로필
   * @param social 소셜 계정
   * @param settings 알림 수신 설정
   */
  public record Snapshot(
      UserProfileDetails profile, SocialIdentityDetails social, Settings settings) {}
}
