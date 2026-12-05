package com.tomo.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.entity.UserAgreement;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class UserPersistenceTest {
  @Autowired private EntityManager entityManager;

  @Autowired private UserRepository userRepository;

  @Autowired private SocialIdentityRepository socialIdentityRepository;

  @Autowired private LoginSessionRepository loginSessionRepository;

  @Autowired private DocumentVersionRepository documentVersionRepository;

  @Autowired private UserAgreementRepository userAgreementRepository;

  @Test
  @DisplayName("신규 사용자는 저장 시 UUID를 발급받고 가입 대기 상태로 저장된다")
  void savesPendingUser() {
    // given
    User user = new User(LocalDateTime.now(ZoneOffset.UTC));

    // when
    User savedUser = userRepository.saveAndFlush(user);
    entityManager.clear();

    // then
    assertThat(UUID.fromString(savedUser.getId())).isNotNull();
    assertThat(userRepository.findById(savedUser.getId()))
        .get()
        .extracting(User::getAccountStatus)
        .isEqualTo(AccountStatus.PENDING);
  }

  @Test
  @DisplayName("제공자와 식별값으로 연결된 소셜 계정을 조회한다")
  void findsSocialIdentity() {
    // given
    User user = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    socialIdentityRepository.saveAndFlush(
        new SocialIdentity(user.getId(), SocialProvider.GOOGLE, "google-subject", null));

    // when
    entityManager.clear();
    Optional<SocialIdentity> result =
        socialIdentityRepository.findByProviderAndProviderSubject(
            SocialProvider.GOOGLE, "google-subject");

    // then
    assertThat(result).isPresent();
    assertThat(result.orElseThrow().getUserId()).isEqualTo(user.getId());
  }

  @Test
  @DisplayName("하나의 사용자는 여러 기기의 로그인 세션을 가질 수 있다")
  void supportsMultipleSessions() {
    // given
    User user = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

    // when
    loginSessionRepository.saveAndFlush(new LoginSession(user.getId(), now, now.plusHours(1)));
    loginSessionRepository.saveAndFlush(new LoginSession(user.getId(), now, now.plusHours(1)));

    entityManager.clear();

    // then
    assertThat(loginSessionRepository.findByUserId(user.getId())).hasSize(2);
  }

  @Test
  @DisplayName("약관 문서 버전과 사용자 동의 이력은 기존 데이터 모델로 저장된다")
  void savesAgreementWithDocumentVersion() {
    // given
    User user = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    DocumentVersion document =
        documentVersionRepository.saveAndFlush(
            new DocumentVersion(
                AgreementType.TERMS_AGREED,
                "1.0",
                "테스트 약관 본문",
                LocalDate.of(2026, 11, 1),
                DocumentPublicationStatus.APPROVED));

    // when
    userAgreementRepository.saveAndFlush(
        new UserAgreement(
            user.getId(),
            document.getDocumentType(),
            document.getId(),
            true,
            LocalDateTime.now(ZoneOffset.UTC)));

    entityManager.clear();

    // then
    assertThat(userAgreementRepository.findByUserId(user.getId()))
        .singleElement()
        .satisfies(
            agreement -> {
              assertThat(agreement.getDocumentVersionId()).isEqualTo(document.getId());
              assertThat(agreement.getAgreementType()).isEqualTo(document.getDocumentType());
              assertThat(agreement.getAgreedYn()).isEqualTo("1");
            });
  }

  @Test
  @DisplayName("로그인 세션은 소유자가 일치할 때만 DB에서 삭제된다")
  void deletesOnlyOwnedLoginSession() {
    // given
    User owner = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    User otherUser = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));

    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

    LoginSession session =
        loginSessionRepository.saveAndFlush(new LoginSession(owner.getId(), now, now.plusHours(1)));

    Long sessionId = session.getId();

    // when
    long otherUserDeletion =
        loginSessionRepository.deleteByIdAndUserId(sessionId, otherUser.getId());

    long ownerDeletion = loginSessionRepository.deleteByIdAndUserId(sessionId, owner.getId());

    loginSessionRepository.flush();
    entityManager.clear();

    // then
    assertThat(otherUserDeletion).isZero();
    assertThat(ownerDeletion).isEqualTo(1L);
    assertThat(loginSessionRepository.findById(sessionId)).isEmpty();
  }

  @Test
  @DisplayName("Repository UPDATE로 로그인 세션의 만료 시각을 갱신한다")
  void updatesSessionExpirationUsingRepository() {
    // given
    User user = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    LoginSession session =
        loginSessionRepository.saveAndFlush(new LoginSession(user.getId(), now, now.plusDays(1)));
    Long sessionId = session.getId();
    LocalDateTime newExpiresAt = now.plusDays(7);

    // when
    int count = loginSessionRepository.updateExpiresAt(sessionId, newExpiresAt);
    entityManager.clear();

    // then
    assertThat(count).isEqualTo(1);
    assertThat(loginSessionRepository.findById(sessionId))
        .get()
        .extracting(LoginSession::getExpiresAt)
        .isEqualTo(newExpiresAt);
  }

  @Test
  @DisplayName("세션 연장 시 푸시 등록은 유지하고 최신 등록은 이전 발송 오류로 해제하지 않는다")
  void preservesAndConditionallyClearsPushRegistration() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 12, 5, 10, 30);
    User owner = userRepository.saveAndFlush(new User(now));
    LoginSession session =
        loginSessionRepository.saveAndFlush(new LoginSession(owner.getId(), now, now.plusDays(1)));
    long id = session.getId();
    String fid = "c123456789012345678901";
    String changed = "d123456789012345678901";
    loginSessionRepository.updatePushRegistration(id, fid, now);
    loginSessionRepository.updateExpiresAt(id, now.plusDays(7));
    assertThat(loginSessionRepository.findById(id).orElseThrow().getPushFid()).isEqualTo(fid);
    loginSessionRepository.updatePushRegistration(id, changed, now.plusSeconds(1));

    // when
    int stale =
        loginSessionRepository.clearMatchingPushRegistration(id, fid, now, now.plusSeconds(2));
    int current =
        loginSessionRepository.clearMatchingPushRegistration(
            id, changed, now.plusSeconds(1), now.plusSeconds(2));

    // then
    assertThat(stale).isZero();
    assertThat(current).isEqualTo(1);
    assertThat(loginSessionRepository.findById(id).orElseThrow().getPushFid()).isNull();
    assertThat(loginSessionRepository.findById(id).orElseThrow().getPushRegistrationUpdatedAt())
        .isEqualTo(now.plusSeconds(2));
  }

  @Test
  @DisplayName("다른 계정의 유효한 설치는 이전할 수 없고 만료된 연결만 해제한다")
  void transfersOnlyEligibleRegistration() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 12, 5, 10, 30);
    User owner = userRepository.saveAndFlush(new User(now.minusDays(1)));
    User other = userRepository.saveAndFlush(new User(now.minusDays(1)));
    LoginSession first =
        loginSessionRepository.saveAndFlush(
            new LoginSession(owner.getId(), now.minusDays(1), now.plusHours(1)));
    LoginSession second =
        loginSessionRepository.saveAndFlush(new LoginSession(other.getId(), now, now.plusDays(1)));
    String fid = "c123456789012345678901";
    loginSessionRepository.updatePushRegistration(first.getId(), fid, now.minusHours(1));

    // when
    int blocked =
        loginSessionRepository.releaseTransferableRegistration(
            first.getId(), fid, now.minusHours(1), now, other.getId(), second.getId(), now);
    int expired =
        loginSessionRepository.releaseTransferableRegistration(
            first.getId(),
            fid,
            now.minusHours(1),
            now.plusHours(1),
            other.getId(),
            second.getId(),
            now.plusHours(1));

    // then
    assertThat(blocked).isZero();
    assertThat(expired).isEqualTo(1);
    assertThat(loginSessionRepository.findByPushFid(fid)).isEmpty();
  }

  @Test
  @DisplayName("같은 계정의 최신 로그인 세션만 이전 설치를 넘겨받을 수 있다")
  void transfersToNewerSessionOfSameAccount() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 12, 5, 10, 30);
    User owner = userRepository.saveAndFlush(new User(now.minusDays(1)));
    LoginSession first =
        loginSessionRepository.saveAndFlush(
            new LoginSession(owner.getId(), now.minusHours(1), now.plusDays(1)));
    LoginSession latest =
        loginSessionRepository.saveAndFlush(new LoginSession(owner.getId(), now, now.plusDays(1)));
    String fid = "c123456789012345678901";
    loginSessionRepository.updatePushRegistration(first.getId(), fid, now.minusMinutes(1));

    // when
    int transferred =
        loginSessionRepository.releaseTransferableRegistration(
            first.getId(), fid, now.minusMinutes(1), now, owner.getId(), latest.getId(), now);
    loginSessionRepository.updatePushRegistration(latest.getId(), fid, now);
    int blocked =
        loginSessionRepository.releaseTransferableRegistration(
            latest.getId(),
            fid,
            now,
            now.plusSeconds(1),
            owner.getId(),
            first.getId(),
            now.plusSeconds(1));

    // then
    assertThat(transferred).isEqualTo(1);
    assertThat(blocked).isZero();
    assertThat(loginSessionRepository.findByPushFid(fid).orElseThrow().getId())
        .isEqualTo(latest.getId());
  }

  @Test
  @DisplayName("만료된 세션의 FID만 해제하고 유효한 세션 및 기존 세션 행은 유지한다")
  void clearsExpiredRegistrationWithoutDeletingSession() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 12, 5, 10, 30);
    User owner = userRepository.saveAndFlush(new User(now.minusDays(1)));
    LoginSession expired =
        loginSessionRepository.saveAndFlush(new LoginSession(owner.getId(), now.minusDays(1), now));
    LoginSession active =
        loginSessionRepository.saveAndFlush(new LoginSession(owner.getId(), now, now.plusDays(1)));
    String fid = "c123456789012345678901";
    String other = "C123456789012345678901";
    loginSessionRepository.updatePushRegistration(expired.getId(), fid, now.minusMinutes(1));
    loginSessionRepository.updatePushRegistration(active.getId(), other, now);

    // when
    loginSessionRepository.clearExpiredPushRegistrations(now, 100);

    // then
    assertThat(loginSessionRepository.findById(expired.getId()).orElseThrow().getPushFid())
        .isNull();
    assertThat(loginSessionRepository.findByPushFid(other).orElseThrow().getId())
        .isEqualTo(active.getId());
  }
}
