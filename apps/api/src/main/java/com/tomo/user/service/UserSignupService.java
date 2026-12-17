package com.tomo.user.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.User;
import com.tomo.user.entity.UserAgreement;
import com.tomo.user.exception.MySqlDuplicateKeyDetector;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 최초 프로필, 필수 동의 세 건, ACTIVE 전환을 하나의 DB 트랜잭션으로 처리한다. */
@Service
public class UserSignupService {
  private final UserRepository userRepository;
  private final DocumentVersionRepository documentVersionRepository;
  private final UserAgreementRepository userAgreementRepository;
  private final NicknameService nicknameService;
  private final Clock clock;
  private final NotificationSettingsAccessService notificationSettingsAccessService;

  /**
   * 기존 회원·동의 저장소와 공통 닉네임 검증을 사용한다.
   *
   * @param userRepository 회원 저장소
   * @param documentVersionRepository 승인 약관 저장소
   * @param userAgreementRepository 동의 이력 저장소
   * @param nicknameService 공통 닉네임 검증
   * @param clock 서버 기준 시계
   * @param notificationSettingsAccessService 기본 알림 설정 초기화 계약
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public UserSignupService(
      UserRepository userRepository,
      DocumentVersionRepository documentVersionRepository,
      UserAgreementRepository userAgreementRepository,
      NicknameService nicknameService,
      Clock clock,
      NotificationSettingsAccessService notificationSettingsAccessService) {
    this.userRepository = userRepository;
    this.documentVersionRepository = documentVersionRepository;
    this.userAgreementRepository = userAgreementRepository;
    this.nicknameService = nicknameService;
    this.clock = clock;
    this.notificationSettingsAccessService = notificationSettingsAccessService;
  }

  /**
   * 외부 이미지 업로드 전에 가입 가능한 PENDING 사용자인지 빠르게 확인한다.
   *
   * <p>이 검사는 업로드 낭비를 줄이기 위한 사전 확인이다. 실제 상태 전환 직전에는 쓰기 잠금으로 동일 조건을 반드시 재검증한다.
   *
   * @param userId Signup Token의 사용자 ID
   * @throws BusinessException 가입 대기 상태가 아닌 경우
   */
  @Transactional(readOnly = true)
  public void ensurePending(String userId) {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
    requirePending(user);
  }

  /**
   * 회원 프로필·약관 이력·활성 상태·기본 알림 설정을 원자적으로 저장한다.
   *
   * <p>Cloudinary 업로드는 호출 전에 완료되어야 한다. 닉네임 중복 조회는 편의 검증이며 최종 동시성 보호는 DB UNIQUE 제약과 사용자 행 잠금으로 수행한다.
   *
   * @param userId Signup Token으로 검증한 사용자 ID
   * @param nickname 검증과 NFC 정규화를 마친 닉네임
   * @param image 업로드 완료 이미지 또는 기본 이미지 정보
   * @throws BusinessException 상태·닉네임 중복·승인 약관 검증에 실패한 경우
   */
  @Transactional
  public void completeSignup(
      String userId, String nickname, ProfileImageService.StoredImage image) {
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
    requirePending(user);

    if (!nicknameService.isAvailable(nickname, userId)) {
      throw new BusinessException(UserErrorCode.DUPLICATE_NICKNAME);
    }

    List<UserAgreement> records = new ArrayList<>(AgreementType.values().length);
    LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    for (AgreementType type : AgreementType.values()) {
      DocumentVersion version =
          documentVersionRepository
              .findCurrentApproved(type, DocumentPublicationStatus.APPROVED)
              .orElseThrow(() -> new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));

      if (version.getId() == null || version.getDocumentType() != type) {
        throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
      }

      records.add(new UserAgreement(userId, type, version.getId(), true, now));
    }

    try {
      int updated =
          userRepository.completePendingSignup(
              userId, nickname, image.url(), image.publicId(), now);
      if (updated != 1) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }
    } catch (DataIntegrityViolationException exception) {
      if (MySqlDuplicateKeyDetector.isDuplicateKey(exception)) {
        throw new BusinessException(UserErrorCode.DUPLICATE_NICKNAME);
      }
      throw exception;
    }

    try {
      userAgreementRepository.saveAll(records);
      userAgreementRepository.flush();
      notificationSettingsAccessService.initialize(userId);
    } catch (DataIntegrityViolationException exception) {
      if (MySqlDuplicateKeyDetector.isDuplicateKey(exception)) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }
      throw exception;
    }
  }

  private static void requirePending(User user) {
    if (user.getAccountStatus() != AccountStatus.PENDING) {
      throw new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
    }
  }
}
