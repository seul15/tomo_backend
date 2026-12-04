package com.tomo.common.auth.session;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;

/**
 * 사용자별 DB 변경을 직렬화하는 공통 인증 잠금 계약.
 *
 * <p>회원 탈퇴와 다른 도메인의 쓰기 요청이 경합하지 않도록 사용자 행 잠금을 제공한다. 호출자는 쓰기 트랜잭션을 시작한 상태에서 사용해야 하며, 사용자 행을 다른 도메인의
 * 데이터보다 먼저 잠가야 한다.
 */
public interface ActiveUserWriteLock {
  /**
   * 상위 업무 트랜잭션이 끝날 때까지 사용자 행을 잠근다.
   *
   * @param userId 사용자 ID
   * @return ACTIVE 회원이면 true
   * @throws BusinessException 사용자 행이 없는 경우
   */
  boolean lockUser(String userId);

  /**
   * 쓰기 요청이 가능한 회원인지 확인하고 사용자 행을 잠근다.
   *
   * @param userId 인증된 사용자 ID
   * @throws BusinessException 회원이 없거나 ACTIVE 상태가 아닌 경우
   */
  default void requireActiveUser(String userId) {
    if (!lockUser(userId)) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
  }

  /**
   * 내부 정리 작업용 잠금. 비활성 계정도 잠그며 사용자 행이 없으면 정합성 오류로 처리한다.
   *
   * @param userId 사용자 ID
   * @return ACTIVE 회원이면 true
   * @throws IllegalStateException 연결된 사용자 행이 없는 경우
   */
  default boolean lockExistingUser(String userId) {
    try {
      return lockUser(userId);
    } catch (BusinessException exception) {
      if (exception.getErrorCode() == AuthErrorCode.INVALID_ACCESS_TOKEN) {
        throw new IllegalStateException("연결된 사용자가 없습니다.", exception);
      }
      throw exception;
    }
  }
}
