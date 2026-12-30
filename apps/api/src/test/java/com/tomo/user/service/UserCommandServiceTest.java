package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.User;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class UserCommandServiceTest {
  private static final String USER_ID = "user-id";
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 4, 0, 0);
  @Mock private UserRepository userRepository;
  @Mock private SocialIdentityRepository socialIdentityRepository;
  @Mock private UserAgreementRepository userAgreementRepository;
  @Mock private NicknameService nicknameService;
  @Mock private ProfileImageService profileImageService;
  private UserCommandService service;

  @BeforeEach
  void setUp() {
    service =
        new UserCommandService(
            userRepository,
            socialIdentityRepository,
            userAgreementRepository,
            nicknameService,
            profileImageService,
            Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  @DisplayName("현재 닉네임을 그대로 요청하면 닉네임 검증과 DB 갱신을 하지 않는다")
  void keepsIdenticalNickname() {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));

    // when
    String previousPublicId = service.updateProfile(USER_ID, "OldTomo", null);

    // then
    assertThat(previousPublicId).isNull();
    verifyNoInteractions(nicknameService, profileImageService);
    verify(userRepository, never())
        .updateActiveProfile(USER_ID, "OldTomo", "old-url", "old-id", NOW);
  }

  @Test
  @DisplayName("이미지만 변경하면 기존 닉네임을 유지하고 이전 이미지 식별자를 반환한다")
  void updatesOnlyImage() {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(userRepository.updateActiveProfile(USER_ID, "OldTomo", "new-url", "new-id", NOW))
        .thenReturn(1);

    // when
    String previousPublicId =
        service.updateProfile(
            USER_ID, null, new ProfileImageService.StoredImage("new-url", "new-id"));

    // then
    assertThat(previousPublicId).isEqualTo("old-id");
    verifyNoInteractions(nicknameService);
  }

  @Test
  @DisplayName("닉네임 형식 오류를 프로필 수정 명세의 INVALID_REQUEST로 반환한다")
  void mapsInvalidNickname() {
    // given
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(user.getNickname()).thenReturn("OldTomo");
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("!"))
        .thenThrow(new BusinessException(UserErrorCode.INVALID_NICKNAME));

    // when
    Throwable thrown = catchThrowable(() -> service.ensureProfileEditable(USER_ID, "!"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
  }

  @Test
  @DisplayName("다른 활성 또는 이용제한 계정이 사용하는 이미지는 삭제하지 않는다")
  void preservesReferencedImage() {
    // given
    when(userRepository.existsByProfileImagePublicIdAndAccountStatusNot(
            "old-id", AccountStatus.DELETE))
        .thenReturn(true);

    // when
    service.deleteUnreferencedImage("old-id");

    // then
    verifyNoInteractions(profileImageService);
  }

  @Test
  @DisplayName("미참조 업로드 이미지만 기존 이미지 서비스를 통해 삭제한다")
  void deletesUnreferencedImage() {
    // given
    when(userRepository.existsByProfileImagePublicIdAndAccountStatusNot(
            "old-id", AccountStatus.DELETE))
        .thenReturn(false);

    // when
    service.deleteUnreferencedImage("old-id");

    // then
    verify(profileImageService).deleteQuietly("old-id");
  }

  @Test
  @DisplayName("다른 회원이 점유한 닉네임은 외부 이미지 업로드 전 중복으로 거부한다")
  void rejectsDuplicateNicknameBeforeUpload() {
    // given
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(user.getNickname()).thenReturn("OldTomo");
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("NewTomo")).thenReturn("NewTomo");
    when(nicknameService.isAvailable("NewTomo", USER_ID)).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> service.ensureProfileEditable(USER_ID, "NewTomo"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_NICKNAME));
    verifyNoInteractions(profileImageService);
  }

  @Test
  @DisplayName("사전 확인 이후 닉네임이 점유되면 최종 저장 단계에서 충돌을 반환한다")
  void rejectsNicknameTakenBeforeUpdate() {
    // given
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(user.getNickname()).thenReturn("OldTomo");
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("NewTomo")).thenReturn("NewTomo");
    when(nicknameService.isAvailable("NewTomo", USER_ID)).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> service.updateProfile(USER_ID, "NewTomo", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_NICKNAME));
    verify(userRepository).findByIdForUpdate(USER_ID);
    verifyNoMoreInteractions(userRepository);
  }

  @Test
  @DisplayName("닉네임 조회 이후 발생한 MySQL UNIQUE 충돌도 DUPLICATE_NICKNAME으로 변환한다")
  void mapsDuplicateKeyDuringUpdate() {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("NewTomo")).thenReturn("NewTomo");
    when(nicknameService.isAvailable("NewTomo", USER_ID)).thenReturn(true);
    when(userRepository.updateActiveProfile(USER_ID, "NewTomo", "old-url", "old-id", NOW))
        .thenThrow(
            new DataIntegrityViolationException(
                "duplicate key", new SQLException("duplicate key", "23000", 1062)));

    // when
    Throwable thrown = catchThrowable(() -> service.updateProfile(USER_ID, "NewTomo", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_NICKNAME));
  }

  @Test
  @DisplayName("프로필 갱신 결과가 0건이면 동시 변경 충돌을 반환한다")
  void rejectsConcurrentProfileUpdate() {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("NewTomo")).thenReturn("NewTomo");
    when(nicknameService.isAvailable("NewTomo", USER_ID)).thenReturn(true);
    when(userRepository.updateActiveProfile(USER_ID, "NewTomo", "old-url", "old-id", NOW))
        .thenReturn(0);

    // when
    Throwable thrown = catchThrowable(() -> service.updateProfile(USER_ID, "NewTomo", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
  }

  @Test
  @DisplayName("MySQL 중복 키가 아닌 무결성 예외는 닉네임 충돌로 변환하지 않는다")
  void preservesNonDuplicateIntegrityViolation() {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(nicknameService.validate("NewTomo")).thenReturn("NewTomo");
    when(nicknameService.isAvailable("NewTomo", USER_ID)).thenReturn(true);
    DataIntegrityViolationException failure =
        new DataIntegrityViolationException(
            "foreign key violation", new SQLException("foreign key violation", "23000", 1452));
    when(userRepository.updateActiveProfile(USER_ID, "NewTomo", "old-url", "old-id", NOW))
        .thenThrow(failure);

    // when
    Throwable thrown = catchThrowable(() -> service.updateProfile(USER_ID, "NewTomo", null));

    // then
    assertThat(thrown).isSameAs(failure);
  }

  private User activeUser() {
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(user.getNickname()).thenReturn("OldTomo");
    when(user.getProfileImage()).thenReturn("old-url");
    when(user.getProfileImagePublicId()).thenReturn("old-id");
    return user;
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "tomo/profiles/new.png")
  @DisplayName("운영 이미지 변경과 기본 이미지 복원 시 영구 URL 없이 식별자만 반영한다")
  void storesObjectKeyOnly(String key) {
    // given
    User user = activeUser();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(userRepository.updateActiveProfile(USER_ID, "OldTomo", null, key, NOW)).thenReturn(1);
    // when
    String previous =
        service.updateProfile(USER_ID, null, new ProfileImageService.StoredImage(null, key));
    // then
    assertThat(previous).isEqualTo("old-id");
    verify(userRepository).updateActiveProfile(USER_ID, "OldTomo", null, key, NOW);
  }
}
