package com.tomo.notification.service;

/** 회원 가입·프로필·설정 API에서 사용하는 알림 수신 설정 계약. */
public interface NotificationSettingsAccessService {
  /**
   * 기존 가입 트랜잭션에서 기본 수신 설정을 초기화한다.
   *
   * @param userId 가입 완료 사용자 ID
   */
  void initialize(String userId);

  /**
   * 본인의 To-do 및 웹 푸시 수신 설정을 한 번에 조회한다.
   *
   * @param userId 사용자 ID
   * @return 수신 설정
   */
  Settings getSettings(String userId);

  /**
   * 본인의 수신 설정을 변경한다.
   *
   * @param userId 인증된 사용자 ID
   * @param enabled To-do 알림 수신 여부. null이면 유지
   * @param pushEnabled 웹 푸시 수신 여부. null이면 유지
   */
  void updateSettings(String userId, Boolean enabled, Boolean pushEnabled);

  /**
   * 사용자별 수신 설정의 불변 조회 결과.
   *
   * @param notificationEnabled To-do 알림 수신 여부
   * @param pushEnabled 웹 푸시 수신 여부
   */
  record Settings(boolean notificationEnabled, boolean pushEnabled) {}
}
