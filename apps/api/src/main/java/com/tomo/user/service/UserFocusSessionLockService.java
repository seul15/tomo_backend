package com.tomo.user.service;

import com.tomo.common.auth.session.ActiveUserWriteLock;

/** 집중 세션 시작·상태 변경 및 내부 정리 작업에서 사용자별 요청을 직렬화하는 계약. */
public interface UserFocusSessionLockService extends ActiveUserWriteLock {
  /**
   * 트랜잭션이 끝날 때까지 사용자 행을 잠근다.
   *
   * @param userId 인증된 사용자 ID
   * @return ACTIVE 회원이면 true
   */
  @Override
  boolean lockUser(String userId);
}
