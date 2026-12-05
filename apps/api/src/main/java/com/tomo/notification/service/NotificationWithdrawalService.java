package com.tomo.notification.service;

/** 회원 탈퇴에서 사용하는 알림·수신 설정 삭제 계약. */
public interface NotificationWithdrawalService {
  /**
   * 회원 행 잠금이 선행된 탈퇴 트랜잭션에서 모든 알림과 설정을 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  void deleteAllByUserId(String userId);
}
