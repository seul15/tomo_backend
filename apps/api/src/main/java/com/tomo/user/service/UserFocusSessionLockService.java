package com.tomo.user.service;

import com.tomo.common.auth.session.ActiveUserWriteLock;

/** 집중 세션 시작 시 사용자별 요청을 직렬화하는 계약. */
public interface UserFocusSessionLockService extends ActiveUserWriteLock {
  /**
   * 트랜잭션이 끝날 때까지 사용자 행을 잠근다.
   *
   * @param userId 인증된 사용자 ID
   * @return 사용자가 집중 세션을 생성할 권한이 있으면 true
   */
  @Override
  boolean lockUser(String userId);
}
