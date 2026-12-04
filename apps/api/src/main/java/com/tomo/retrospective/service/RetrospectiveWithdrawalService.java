package com.tomo.retrospective.service;

import java.util.List;

/** 회원 탈퇴에서 사용하는 집중 회고 삭제 계약. */
public interface RetrospectiveWithdrawalService {
  /**
   * 탈퇴 대상 집중 세션의 회고와 방해요소를 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   */
  void deleteBySessionIds(List<String> sessionIds);
}
