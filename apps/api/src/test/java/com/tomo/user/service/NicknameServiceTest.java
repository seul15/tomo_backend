package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.AccessSessionValidator;
import com.tomo.common.auth.token.AccessTokenClaims;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.User;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NicknameServiceTest {
  @Mock private UserRepository userRepository;
  @Mock private SignupTokenProvider signupTokenProvider;
  @Mock private AccessTokenProvider accessTokenProvider;
  @Mock private AccessSessionValidator accessSessionValidator;
  private NicknameService nicknameService;

  @BeforeEach
  void setUp() {
    nicknameService =
        new NicknameService(
            userRepository, signupTokenProvider, accessTokenProvider, accessSessionValidator);
  }

  @Test
  @DisplayName("유효한 닉네임은 NFC로 정규화한다")
  void normalizesNfc() {
    // when
    String result = nicknameService.validate("\u1100\u1161\u1102\u1161");

    // then
    assertThat(result).isEqualTo("가나");
  }

  @Test
  @DisplayName("공백·특수기호·13자 닉네임은 거부한다")
  void rejectsInvalidFormat() {
    // when
    // then
    for (String nickname : new String[] {"테", "토 모", "a_a", "1234567890123"}) {
      assertThatThrownBy(() -> nicknameService.validate(nickname))
          .isInstanceOfSatisfying(
              BusinessException.class,
              exception ->
                  assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.INVALID_NICKNAME));
    }
  }

  @Test
  @DisplayName("금칙어는 완전 일치와 포함 규칙을 구분하고 영문 대소문자를 무시한다")
  void appliesBlacklist() {
    // when
    // then
    assertThatThrownBy(() -> nicknameService.validate("ADMIN3"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.INVALID_NICKNAME));
    assertThatThrownBy(() -> nicknameService.validate("토모")).isInstanceOf(BusinessException.class);
    assertThat(nicknameService.validate("토모친구")).isEqualTo("토모친구");
  }

  @Test
  @DisplayName("탈퇴 계정을 제외한 중복 조회 결과를 그대로 반환한다")
  void detectsOccupiedNickname() {
    // given
    when(userRepository.existsByNicknameIgnoreCaseAndIdNotAndAccountStatusNot(
            "사용자12", "member", AccountStatus.DELETE))
        .thenReturn(true);

    // when
    boolean available = nicknameService.isAvailable("사용자12", "member");

    // then
    assertThat(available).isFalse();
  }

  @Test
  @DisplayName("PENDING 회원의 Signup Token으로 닉네임 중복을 조회한다")
  void checksNicknameWithSignupToken() {
    // given
    String token = tokenWithType("SIGNUP");
    User user = mock(User.class);

    when(signupTokenProvider.verify(token)).thenReturn("member");
    when(userRepository.findById("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);
    when(userRepository.existsByNicknameIgnoreCaseAndIdNotAndAccountStatusNot(
            "집중토모", "member", AccountStatus.DELETE))
        .thenReturn(true);

    // when
    boolean result = nicknameService.checkAvailability("Bearer " + token, "집중토모");

    // then
    assertThat(result).isFalse();
  }

  @Test
  @DisplayName("ACTIVE 회원은 유효한 로그인 세션으로 닉네임을 조회한다")
  void checksNicknameWithAccessToken() {
    // given
    String token = tokenWithType("ACCESS");
    User user = mock(User.class);

    when(accessTokenProvider.verify(token)).thenReturn(new AccessTokenClaims("member", 10L));
    when(accessSessionValidator.isValidAccessSession("member", 10L)).thenReturn(true);
    when(userRepository.findById("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);

    // when
    boolean result = nicknameService.checkAvailability("Bearer " + token, "집중토모");

    // then
    assertThat(result).isTrue();
  }

  @Test
  @DisplayName("만료된 Signup Token은 INVALID_SIGNUP_TOKEN을 반환한다")
  void rejectsExpiredSignupToken() {
    // given
    String token = tokenWithType("SIGNUP");

    when(signupTokenProvider.verify(token))
        .thenThrow(new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN));

    // when
    // then
    assertThatThrownBy(() -> nicknameService.checkAvailability("Bearer " + token, "집중토모"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_SIGNUP_TOKEN));
  }

  @Test
  @DisplayName("만료된 Access Token은 INVALID_ACCESS_TOKEN을 반환한다")
  void rejectsExpiredAccessToken() {
    // given
    String token = tokenWithType("ACCESS");

    when(accessTokenProvider.verify(token))
        .thenThrow(new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));

    // when
    // then
    assertThatThrownBy(() -> nicknameService.checkAvailability("Bearer " + token, "집중토모"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
  }

  @Test
  @DisplayName("로그인 세션이 무효하면 닉네임 조회를 거부한다")
  void rejectsInvalidAccessSession() {
    // given
    String token = tokenWithType("ACCESS");

    when(accessTokenProvider.verify(token)).thenReturn(new AccessTokenClaims("member", 10L));

    // isValidAccessSession()은 기본값 false

    // when
    // then
    assertThatThrownBy(() -> nicknameService.checkAvailability("Bearer " + token, "집중토모"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
  }

  @Test
  @DisplayName("ACTIVE 계정은 기존 Signup Token으로 닉네임을 조회할 수 없다")
  void rejectsSignupTokenForActiveUser() {
    // given
    String token = tokenWithType("SIGNUP");
    User user = mock(User.class);

    when(signupTokenProvider.verify(token)).thenReturn("member");
    when(userRepository.findById("member")).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);

    // when
    // then
    assertThatThrownBy(() -> nicknameService.checkAvailability("Bearer " + token, "집중토모"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_SIGNUP_TOKEN));
  }

  private static String tokenWithType(String type) {
    String json = "{\"token_type\":\"" + type + "\"}";
    String payload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(json.getBytes(StandardCharsets.UTF_8));

    return "e30." + payload + ".signature";
  }
}
