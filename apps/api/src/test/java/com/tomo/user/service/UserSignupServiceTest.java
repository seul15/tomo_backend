package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.User;
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UserSignupServiceTest {
  @Mock private UserRepository userRepository;
  @Mock private DocumentVersionRepository documentVersionRepository;
  @Mock private UserAgreementRepository userAgreementRepository;
  @Mock private NicknameService nicknameService;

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
            org.mockito.ArgumentMatchers.argThat(
                agreements -> {
                  int count = 0;
                  for (Object ignored : agreements) {
                    count++;
                  }
                  return count == 3;
                }));
    verify(userAgreementRepository).flush();
  }

  @Test
  @DisplayName("이미 ACTIVE인 회원의 가입 요청은 약관 조회 전 거부한다")
  void rejectsRepeatedSignup() {
    // given
    UserSignupService service = service();
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(userRepository.findByIdForUpdate("member")).thenReturn(Optional.of(user));

    // when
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

  private UserSignupService service() {
    return new UserSignupService(
        userRepository, documentVersionRepository, userAgreementRepository, nicknameService, CLOCK);
  }
}
