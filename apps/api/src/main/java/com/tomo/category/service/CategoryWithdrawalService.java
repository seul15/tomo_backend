package com.tomo.category.service;

/** 회원 탈퇴에서 사용하는 공부 카테고리 삭제 계약. */
public interface CategoryWithdrawalService {
  /**
   * 회원 탈퇴 트랜잭션에서 해당 회원의 데이터를 물리 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  void deleteAllByUserId(String userId);
}
