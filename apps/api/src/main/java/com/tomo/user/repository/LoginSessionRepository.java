package com.tomo.user.repository;

import com.tomo.user.entity.LoginSession;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 기기별 로그인 세션 영속성 접근 계약. */
public interface LoginSessionRepository extends JpaRepository<LoginSession, Long> {
  /**
   * 사용자에게 발급된 로그인 세션 목록을 조회한다.
   *
   * @param userId 사용자 ID
   * @return 로그인 세션 목록
   */
  List<LoginSession> findByUserId(String userId);

  /**
   * 탈퇴 시 사용자 행 잠금 아래 모든 세션의 최신 만료 시각을 잠금 조회한다.
   *
   * @param userId 탈퇴할 사용자 ID
   * @return 모든 로그인 세션
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from LoginSession s where s.userId = :userId order by s.id")
  List<LoginSession> findAllByUserIdForUpdate(@Param("userId") String userId);

  /**
   * 회원의 모든 로그인 세션을 물리 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제한 행 수
   */
  @Modifying
  @Query("delete from LoginSession s where s.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);

  /**
   * 로그인 세션 ID와 소유자 ID가 모두 일치하는 세션을 삭제한다.
   *
   * @param id 로그인 세션 ID
   * @param userId 세션 소유자 ID
   * @return 삭제한 세션 수
   */
  long deleteByIdAndUserId(Long id, String userId);

  /**
   * 로그인 세션을 배타적 DB 잠금으로 조회한다. 호출자는 쓰기 트랜잭션을 열어야 한다.
   *
   * @param sessionId 로그인 세션 ID
   * @return 조회된 세션. 없으면 빈 Optional
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from LoginSession s where s.id = :sessionId")
  Optional<LoginSession> findByIdForUpdate(@Param("sessionId") Long sessionId);

  /**
   * 로그인 세션의 만료 시각을 JPQL UPDATE로 갱신한다. Entity 변경 메서드를 사용하지 않는다.
   *
   * @param sessionId 로그인 세션 ID
   * @param expiresAt 새 만료 시각(UTC)
   * @return 갱신된 DB 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update LoginSession s set s.expiresAt = :expiresAt where s.id = :sessionId")
  int updateExpiresAt(
      @Param("sessionId") Long sessionId, @Param("expiresAt") LocalDateTime expiresAt);

  /**
   * 동일 Firebase 설치에 연결된 세션을 조회한다. UNIQUE 제약의 최종 검증은 DB가 수행한다.
   *
   * @param pushFid Firebase 설치 ID
   * @return 기존 연결 세션
   */
  Optional<LoginSession> findByPushFid(String pushFid);

  /**
   * 사용자의 만료되지 않은 등록 세션을 조회한다.
   *
   * @param userId 사용자 ID
   * @param now UTC 기준 시각
   * @return 유효한 등록 세션
   */
  List<LoginSession> findByUserIdAndExpiresAtAfterAndPushFidIsNotNullOrderByIdAsc(
      String userId, LocalDateTime now);

  /**
   * 잠금 조회한 현재 세션의 등록 상태와 서버 버전을 저장한다.
   *
   * @param sessionId 로그인 세션 ID
   * @param fid 설치 ID 또는 해제(null)
   * @param updatedAt 서버 등록 버전
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update LoginSession s set s.pushFid = :fid, s.pushRegistrationUpdatedAt = :updatedAt where s.id = :sessionId")
  int updatePushRegistration(
      @Param("sessionId") long sessionId,
      @Param("fid") String fid,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 발송했던 등록 스냅샷과 일치할 때만 무효 등록을 해제한다.
   *
   * @param sessionId 로그인 세션 ID
   * @param fid 발송했던 설치 ID
   * @param previousVersion 발송했던 등록 버전
   * @param nextVersion 해제 후 등록 버전
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update LoginSession s set s.pushFid = null, s.pushRegistrationUpdatedAt = :nextVersion "
          + "where s.id = :sessionId and s.pushFid = :fid and s.pushRegistrationUpdatedAt = :previousVersion")
  int clearMatchingPushRegistration(
      @Param("sessionId") long sessionId,
      @Param("fid") String fid,
      @Param("previousVersion") LocalDateTime previousVersion,
      @Param("nextVersion") LocalDateTime nextVersion);

  /**
   * 동일 설치의 이전 연결을 해제한다. 다른 계정은 만료된 세션인 경우에만 해제한다.
   *
   * @param linkedId 이전 연결 세션 ID
   * @param fid 기존 Firebase 설치 ID
   * @param previousVersion 기존 등록 버전
   * @param nextVersion 해제 후 서버 버전
   * @param userId 현재 사용자 ID
   * @param sessionId 현재 세션 ID
   * @param now UTC 만료 기준
   * @return 해제 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update LoginSession s set s.pushFid = null, s.pushRegistrationUpdatedAt = :nextVersion "
          + "where s.id = :linkedId and s.pushFid = :fid and s.pushRegistrationUpdatedAt = :previousVersion "
          + "and (s.expiresAt <= :now or (s.userId = :userId and s.id < :sessionId))")
  int releaseTransferableRegistration(
      @Param("linkedId") long linkedId,
      @Param("fid") String fid,
      @Param("previousVersion") LocalDateTime previousVersion,
      @Param("nextVersion") LocalDateTime nextVersion,
      @Param("userId") String userId,
      @Param("sessionId") long sessionId,
      @Param("now") LocalDateTime now);

  /**
   * 만료 세션의 등록 정보만 제한된 단위로 해제한다. 세션 자체는 삭제하지 않는다.
   *
   * @param now UTC 만료 기준
   * @param limit 최대 해제 건수
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      value =
          "update login_sessions set push_fid = null, push_registration_updated_at = "
              + "greatest(:now, timestampadd(MICROSECOND, 1, push_registration_updated_at)) "
              + "where expires_at <= :now and push_fid is not null order by login_session_id limit :limit",
      nativeQuery = true)
  int clearExpiredPushRegistrations(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
