package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class UserSignupServiceTest {
  @Mock private UserRepository userRepository;
  @Mock private DocumentVersionRepository documentVersionRepository;
  @Mock private UserAgreementRepository userAgreementRepository;
  @Mock private NicknameService nicknameService;
  @Mock private NotificationSettingsAccessService notificationSettingsAccessService;

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-29T00:00:00Z"), ZoneOffset.UTC);

  @Test
  @DisplayName("세 개의 현재 승인 문서를 조회해 동의를 저장하고 ACTIVE로 전환한다")
  void persistsAgreementsAndActivatesUser() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);
    when(documentVersionRepository.findCurrentApproved(
            any(AgreementType.class), eq(DocumentPublicationStatus.APPROVED)))
        .thenAnswer(
            invocation -> {
              AgreementType type = invocation.getArgument(0);
              DocumentVersion version = mock(DocumentVersion.class);
              when(version.getId()).thenReturn((long) type.ordinal() + 1);
              when(version.getDocumentType()).thenReturn(type);
              return Optional.of(version);
            });
    when(userRepository.completePendingSignup(
            eq("member"),
            eq("집중토모"),
            eq("https://example.com/default.png"),
            org.mockito.ArgumentMatchers.isNull(),
            any(LocalDateTime.class)))
        .thenReturn(1);

    // when
    service.completeSignup(
        "member",
        "집중토모",
        new ProfileImageService.StoredImage("https://example.com/default.png", null));

    // then

    verify(userAgreementRepository)
        .saveAll(
            org.mockito.ArgumentMatchers.<Iterable<UserAgreement>>argThat(
                agreements -> {
                  EnumSet<AgreementType> savedTypes = EnumSet.noneOf(AgreementType.class);
                  int count = 0;

                  for (UserAgreement agreement : agreements) {
                    AgreementType type = agreement.getAgreementType();

                    if (type == null
                        || !"member".equals(agreement.getUserId())
                        || !"1".equals(agreement.getAgreedYn())
                        || !Long.valueOf(type.ordinal() + 1L)
                            .equals(agreement.getDocumentVersionId())) {
                      return false;
                    }

                    savedTypes.add(type);
                    count++;
                  }

                  return count == 3 && savedTypes.equals(EnumSet.allOf(AgreementType.class));
                }));

    verify(userAgreementRepository).flush();
    verify(notificationSettingsAccessService).initialize("member");
  }

  @Test
  @DisplayName("이미 ACTIVE인 회원의 가입 요청은 약관 조회 전 거부한다")
  void rejectsRepeatedSignup() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));

    // then
    assertThatThrownBy(
            () ->
                service.completeSignup(
                    "member",
                    "집중토모",
                    new ProfileImageService.StoredImage("https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                org.assertj.core.api.Assertions.assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.INVALID_SIGNUP_TOKEN));
    verifyNoInteractions(documentVersionRepository, userAgreementRepository, nicknameService);
  }

  @Test
  @DisplayName("닉네임이 이미 사용 중이면 가입을 거부하고 약관을 저장하지 않는다")
  void rejectsDuplicateNickname() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);

    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(false);

    // then
    assertThatThrownBy(
            () ->
                service.completeSignup(
                    "member",
                    "집중토모",
                    new ProfileImageService.StoredImage("https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));

    verify(nicknameService).isAvailable("집중토모", "member");
    verifyNoInteractions(documentVersionRepository, userAgreementRepository);

    verify(userRepository, never()).completePendingSignup(any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("현재 승인된 필수 약관이 없으면 가입을 완료하지 않는다")
  void rejectsMissingApprovedAgreement() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);

    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);

    when(documentVersionRepository.findCurrentApproved(
            AgreementType.AGE_14_OR_OLDER, DocumentPublicationStatus.APPROVED))
        .thenReturn(Optional.empty());

    // then
    assertThatThrownBy(
            () ->
                service.completeSignup(
                    "member",
                    "집중토모",
                    new ProfileImageService.StoredImage("https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));

    verifyNoInteractions(userAgreementRepository);
    verify(userRepository, never()).completePendingSignup(any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("회원 상태 변경 결과가 0건이면 가입 완료를 거부한다")
  void rejectsFailedStateTransition() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);

    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);

    when(documentVersionRepository.findCurrentApproved(
            any(AgreementType.class), eq(DocumentPublicationStatus.APPROVED)))
        .thenAnswer(
            invocation -> {
              AgreementType type = invocation.getArgument(0);
              DocumentVersion version = mock(DocumentVersion.class);
              when(version.getId()).thenReturn((long) type.ordinal() + 1);
              when(version.getDocumentType()).thenReturn(type);
              return Optional.of(version);
            });

    when(userRepository.completePendingSignup(
            eq("member"),
            eq("집중토모"),
            eq("https://example.com/default.png"),
            org.mockito.ArgumentMatchers.isNull(),
            any(LocalDateTime.class)))
        .thenReturn(0);

    // then
    assertThatThrownBy(
            () ->
                service.completeSignup(
                    "member",
                    "집중토모",
                    new ProfileImageService.StoredImage("https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));

    verifyNoInteractions(userAgreementRepository);
  }

  @Test
  @DisplayName("MySQL 중복 키 오류는 409 CONCURRENT_REQUEST_CONFLICT로 반환한다")
  void handlesDuplicateKeyAsConflict() {
    // given
    prepareSignupForDatabaseFailure();

    DataIntegrityViolationException failure =
        new DataIntegrityViolationException(
            "중복 키 오류", new SQLException("Duplicate entry", "23000", 1062));

    when(userRepository.completePendingSignup(
            eq("member"),
            eq("집중토모"),
            eq("https://example.com/default.png"),
            org.mockito.ArgumentMatchers.isNull(),
            any(LocalDateTime.class)))
        .thenThrow(failure);

    // then
    assertThatThrownBy(
            () ->
                service()
                    .completeSignup(
                        "member",
                        "집중토모",
                        new ProfileImageService.StoredImage(
                            "https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));

    verifyNoInteractions(userAgreementRepository);
  }

  @Test
  @DisplayName("외래 키 제약 오류는 동시 요청 충돌로 변환하지 않는다")
  void doesNotTreatForeignKeyFailureAsConflict() {
    // given
    prepareSignupForDatabaseFailure();

    DataIntegrityViolationException failure =
        new DataIntegrityViolationException(
            "외래 키 제약 오류", new SQLException("Cannot add or update a child row", "23000", 1452));

    when(userRepository.completePendingSignup(
            eq("member"),
            eq("집중토모"),
            eq("https://example.com/default.png"),
            org.mockito.ArgumentMatchers.isNull(),
            any(LocalDateTime.class)))
        .thenThrow(failure);

    // then
    assertThatThrownBy(
            () ->
                service()
                    .completeSignup(
                        "member",
                        "집중토모",
                        new ProfileImageService.StoredImage(
                            "https://example.com/default.png", null)))
        .isSameAs(failure);

    verifyNoInteractions(userAgreementRepository);
  }

  @Test
  @DisplayName("약관 문서 버전 ID가 없으면 가입을 거부한다")
  void rejectsMissingDocumentVersionId() {
    // given
    User user = mock(User.class);
    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);

    DocumentVersion version = mock(DocumentVersion.class);
    when(documentVersionRepository.findCurrentApproved(
            AgreementType.AGE_14_OR_OLDER, DocumentPublicationStatus.APPROVED))
        .thenReturn(Optional.of(version));

    // when & then
    assertThatThrownBy(
            () ->
                service()
                    .completeSignup(
                        "member",
                        "집중토모",
                        new ProfileImageService.StoredImage(
                            "https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));

    verifyNoInteractions(userAgreementRepository);
  }

  @Test
  @DisplayName("약관 문서 유형이 일치하지 않으면 가입을 거부한다")
  void rejectsMismatchedAgreementType() {
    // given
    User user = mock(User.class);
    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);

    DocumentVersion version = mock(DocumentVersion.class);
    when(version.getId()).thenReturn(1L);
    when(version.getDocumentType()).thenReturn(AgreementType.TERMS_AGREED);

    when(documentVersionRepository.findCurrentApproved(
            AgreementType.AGE_14_OR_OLDER, DocumentPublicationStatus.APPROVED))
        .thenReturn(Optional.of(version));

    // when & then
    assertThatThrownBy(
            () ->
                service()
                    .completeSignup(
                        "member",
                        "집중토모",
                        new ProfileImageService.StoredImage(
                            "https://example.com/default.png", null)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));

    verifyNoInteractions(userAgreementRepository);
  }

  private void prepareSignupForDatabaseFailure() {
    User user = mock(User.class);

    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(nicknameService.isAvailable("집중토모", "member")).thenReturn(true);

    when(documentVersionRepository.findCurrentApproved(
            any(AgreementType.class), eq(DocumentPublicationStatus.APPROVED)))
        .thenAnswer(
            invocation -> {
              AgreementType type = invocation.getArgument(0);
              DocumentVersion version = mock(DocumentVersion.class);

              when(version.getId()).thenReturn((long) type.ordinal() + 1);
              when(version.getDocumentType()).thenReturn(type);

              return Optional.of(version);
            });
  }

  private UserSignupService service() {
    return new UserSignupService(
        userRepository,
        documentVersionRepository,
        userAgreementRepository,
        nicknameService,
        CLOCK,
        notificationSettingsAccessService);
  }
}
