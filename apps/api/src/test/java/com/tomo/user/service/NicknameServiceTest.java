package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.session.AccessSessionValidator;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.UserRepository;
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
}
