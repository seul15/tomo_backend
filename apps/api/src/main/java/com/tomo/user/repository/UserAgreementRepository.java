package com.tomo.user.repository;

import com.tomo.user.entity.UserAgreement;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사용자 동의 이력 조회·저장 Repository. */
public interface UserAgreementRepository extends JpaRepository<UserAgreement, Long> {
  /**
   * 사용자의 가입 동의 이력을 모두 조회한다.
   *
   * @param userId 사용자 ID
   * @return 동의 이력
   */
  List<UserAgreement> findByUserId(String userId);

  /**
   * 탈퇴 회원의 데이터를 물리 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from UserAgreement a where a.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);
}
