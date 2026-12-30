package com.tomo.user.repository;

import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.User;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사용자 영속성 접근 계약. */
public interface UserRepository extends JpaRepository<User, String> {
  /**
   * 보관 기한이 지난 가입 대기 사용자를 생성 시각 순으로 잠금 조회한다.
   *
   * @param cutoff 보관 기한 경계(UTC)
   * @param pageable 조회 배치
   * @return 삭제 후보
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
          select u from User u
          where u.accountStatus = com.tomo.user.entity.AccountStatus.PENDING
            and u.createdAt <= :cutoff
          order by u.createdAt, u.id
          """)
  List<User> findExpiredPendingUsersForUpdate(
      @Param("cutoff") LocalDateTime cutoff, Pageable pageable);

  /**
   * 잠금 조회된 만료 가입 대기 사용자만 삭제한다.
   *
   * @param userIds 잠금 조회된 사용자 ID
   * @param cutoff 보관 기한 경계(UTC)
   * @return 삭제한 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
          delete from User u
          where u.id in :userIds
            and u.accountStatus = com.tomo.user.entity.AccountStatus.PENDING
            and u.createdAt <= :cutoff
          """)
  int deleteExpiredPendingUsers(
      @Param("userIds") List<String> userIds, @Param("cutoff") LocalDateTime cutoff);

  /**
   * 아직 가입 대기 상태인 사용자만 즉시 삭제한다.
   *
   * @param userId 사용자 ID
   * @return 삭제한 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
          delete from User u
          where u.id = :userId
            and u.accountStatus = com.tomo.user.entity.AccountStatus.PENDING
          """)
  int deletePendingUser(@Param("userId") String userId);

  /**
   * 잠금 조회한 활성 회원의 최종 프로필 값을 저장한다.
   *
   * @param userId 회원 ID
   * @param nickname 최종 닉네임
   * @param imageUrl 최종 이미지 URL
   * @param publicId 최종 업로드 식별자
   * @param updatedAt 수정 시각(UTC)
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
          update User u set u.nickname = :nickname, u.profileImage = :imageUrl,
              u.profileImagePublicId = :publicId, u.updatedAt = :updatedAt
          where u.id = :userId and u.accountStatus = com.tomo.user.entity.AccountStatus.ACTIVE
          """)
  int updateActiveProfile(
      @Param("userId") String userId,
      @Param("nickname") String nickname,
      @Param("imageUrl") String imageUrl,
      @Param("publicId") String publicId,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 회원 ID는 유지하고 개인정보를 초기화하여 DELETE 상태로 전환한다.
   *
   * @param userId 회원 ID
   * @param updatedAt 탈퇴 시각(UTC)
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
          update User u set u.nickname = null, u.profileImage = null, u.profileImagePublicId = null,
              u.accountStatus = com.tomo.user.entity.AccountStatus.DELETE, u.updatedAt = :updatedAt
          where u.id = :userId and u.accountStatus = com.tomo.user.entity.AccountStatus.ACTIVE
          """)
  int withdrawActiveUser(
      @Param("userId") String userId, @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 로그인·프로필 변경·회원 탈퇴 및 연관 데이터 쓰기 요청을 직렬화하기 위해 회원 행을 잠근다.
   *
   * @param userId 조회할 사용자 ID
   * @return 잠금 조회된 회원
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.id = :userId")
  Optional<User> findByIdForUpdate(@Param("userId") String userId);

  /**
   * 탈퇴 계정을 제외하고 대소문자를 구분하지 않는 닉네임 점유를 조회한다.
   *
   * @param nickname NFC 검증된 닉네임
   * @param userId 현재 사용자 ID
   * @param excludedStatus 닉네임 점유에서 제외할 상태
   * @return 다른 계정이 사용 중이면 true
   */
  boolean existsByNicknameIgnoreCaseAndIdNotAndAccountStatusNot(
      String nickname, String userId, AccountStatus excludedStatus);

  /**
   * 프로필 이미지가 활성 또는 이용 제한 계정에서 참조되는지 확인한다.
   *
   * @param publicId 저장소의 public ID
   * @param excludedStatus 참조 대상에서 제외할 회원 상태
   * @return 해당 이미지가 유효 계정에서 참조되면 true
   */
  boolean existsByProfileImagePublicIdAndAccountStatusNot(
      String publicId, AccountStatus excludedStatus);

  /**
   * PENDING 회원의 프로필을 저장하고 ACTIVE로 전환한다.
   *
   * <p>사용자 행 잠금과 같은 트랜잭션에서 사용하며 감사 시간을 명시적으로 설정한다.
   *
   * @param userId 가입 대기 사용자 ID
   * @param nickname 검증한 닉네임
   * @param imageUrl 업로드 또는 기본 프로필 이미지 URL
   * @param publicId 업로드 이미지 식별자. 기본 이미지면 null
   * @param updatedAt 변경 시각(UTC)
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
          update User u
          set u.nickname = :nickname,
              u.profileImage = :imageUrl,
              u.profileImagePublicId = :publicId,
              u.accountStatus = com.tomo.user.entity.AccountStatus.ACTIVE,
              u.updatedAt = :updatedAt
          where u.id = :userId
            and u.accountStatus = com.tomo.user.entity.AccountStatus.PENDING
          """)
  int completePendingSignup(
      @Param("userId") String userId,
      @Param("nickname") String nickname,
      @Param("imageUrl") String imageUrl,
      @Param("publicId") String publicId,
      @Param("updatedAt") LocalDateTime updatedAt);
}
