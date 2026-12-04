package com.tomo.focus.service;

import java.util.List;

/** 회원 탈퇴에서 사용하는 집중 세션 삭제 계약. */
public interface FocusWithdrawalService {
  /**
   * 삭제 대상 세션 ID를 조회한다. 회원 행 잠금이 선행되어야 한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제할 집중 세션 ID 목록
   */
  List<String> findSessionIdsForWithdrawal(String userId);

  /**
   * 회고 삭제 후 집중 세션 및 하위 기록을 삭제하고 Redis 정리 이벤트를 기록한다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  void deleteAllByUserId(String userId);
}
