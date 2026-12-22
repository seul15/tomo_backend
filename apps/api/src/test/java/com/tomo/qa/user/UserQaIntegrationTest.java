package com.tomo.qa.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomo.integration.storage.CloudinaryProfileImageClient.UploadedImage;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.service.UserCommandService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

class UserQaIntegrationTest extends UserQaSupport {

  @MockitoSpyBean private UserAgreementRepository agreementStore;
  @MockitoSpyBean private UserCommandService commands;
  @MockitoSpyBean private DocumentVersionRepository documents;
  @Autowired private NotificationSettingsAccessService settings;

  @Test
  @DisplayName("BE-04-1: 가입하면 필수 동의 3건과 기본 이미지를 저장하고 로그인한다")
  void be041CompleteSignup() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);

    // when
    JsonNode responseBody = success(signup(token, "가입테스트")).path("data");

    // then
    assertThat(getUser(id).getAccountStatus().name()).isEqualTo("ACTIVE");
    assertThat(getUser(id).getProfileImage()).isEqualTo(DEFAULT_IMAGE);
    assertThat(getUser(id).getProfileImagePublicId()).isNull();
    assertDefaultSettings(id);
    assertThat(countAgreements(id)).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(id)).isOne();
    assertThat(responseBody.path("accessToken").asText("")).isNotBlank();
    success(refresh(responseBody.path("refreshToken").asText()));
  }

  @DisplayName("BE-04-2: 필수 동의를 모두 제출하지 않으면 가입을 거부한다")
  @ParameterizedTest(name = "BE-04-2: {0}")
  @MethodSource("missingConsentCases")
  void be042RejectsMissingConsent(String scenario, String field, String value) throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    ObjectNode body = signupBody("가입테스트");
    ObjectNode target = field.equals("agreements") ? body : (ObjectNode) body.get("agreements");
    switch (value) {
      case "missing" -> target.remove(field);
      case "null" -> target.putNull(field);
      default -> target.put(field, false);
    }

    // when
    ResultActions response = sendProfile(HttpMethod.POST, token, body.toString());

    // then
    error(response, 400, INVALID);
    assertPendingUnchanged(id);
    verifyNoInteractions(images);
  }

  private static Stream<Arguments> missingConsentCases() {
    return Stream.of(
        Arguments.of("만 14세 이상 확인 항목이 빠지면 가입을 거부한다", "age14OrOlder", "missing"),
        Arguments.of("만 14세 이상 확인 항목이 비어 있으면 가입을 거부한다", "age14OrOlder", "null"),
        Arguments.of("만 14세 이상임을 확인하지 않으면 가입을 거부한다", "age14OrOlder", "false"),
        Arguments.of("이용약관 동의 항목이 빠지면 가입을 거부한다", "termsAgreed", "missing"),
        Arguments.of("이용약관 동의 항목이 비어 있으면 가입을 거부한다", "termsAgreed", "null"),
        Arguments.of("이용약관에 동의하지 않으면 가입을 거부한다", "termsAgreed", "false"),
        Arguments.of("개인정보 수집 동의 항목이 빠지면 가입을 거부한다", "privacyAgreed", "missing"),
        Arguments.of("개인정보 수집 동의 항목이 비어 있으면 가입을 거부한다", "privacyAgreed", "null"),
        Arguments.of("개인정보 수집에 동의하지 않으면 가입을 거부한다", "privacyAgreed", "false"),
        Arguments.of("동의 정보 전체가 빠지면 가입을 거부한다", "agreements", "missing"),
        Arguments.of("동의 정보 전체가 비어 있으면 가입을 거부한다", "agreements", "null"));
  }

  @Test
  @DisplayName("BE-EDGE-12: 가입 토큰 만료 직전에는 가입할 수 있다")
  void beEdge12SignupBeforeExpiry() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    clock.set(clock.instant().plusSeconds(SIGNUP_TTL_SECONDS - 1));

    // when
    ResultActions response = signup(token, "만료확인");

    // then
    success(response);
  }

  @Test
  @DisplayName("BE-EDGE-12: 가입 토큰 만료 정각에는 가입을 거부한다")
  void beEdge12SignupAtExpiry() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    clock.set(clock.instant().plusSeconds(SIGNUP_TTL_SECONDS));

    // when
    ResultActions response = signup(token, "만료확인");

    // then
    error(response, 401, "INVALID_SIGNUP_TOKEN");
    assertPendingUnchanged(id);
  }

  @Test
  @DisplayName("BE-EDGE-12: 가입 토큰 만료 직후에는 가입을 거부한다")
  void beEdge12SignupAfterExpiry() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    clock.set(clock.instant().plusSeconds(SIGNUP_TTL_SECONDS + 1));

    // when
    ResultActions response = signup(token, "만료확인");

    // then
    error(response, 401, "INVALID_SIGNUP_TOKEN");
    assertPendingUnchanged(id);
  }

  @Test
  @DisplayName("BE-EDGE-21: 가입 토큰은 프로필 조회와 가입 완료 후 재사용이 차단된다")
  void beEdge21SingleSignup() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);

    // when
    ResultActions lookup = mockMvc.perform(get(PROFILE).header("Authorization", "Bearer " + token));
    ResultActions completed = signup(token, "가입확인");
    ResultActions repeated = signup(token, "가입확인");

    // then
    error(lookup, 401, INVALID_ACCESS);
    success(completed);
    error(repeated, 401, "INVALID_SIGNUP_TOKEN");
    assertDefaultSettings(id);
    assertThat(countAgreements(id)).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(id)).isOne();
  }

  @Test
  @DisplayName("BE-EDGE-21: 동시 가입 요청에서도 동의와 로그인 세션은 한 번만 저장한다")
  void beEdge21ConcurrentSignup() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);

    // when
    List<ResultActions> results =
        runConcurrently(() -> signup(token, "동시가입"), () -> signup(token, "동시가입"));

    // then
    assertThat(results).filteredOn(r -> r.andReturn().getResponse().getStatus() == 200).hasSize(1);
    for (ResultActions result : results) {
      int status = result.andReturn().getResponse().getStatus();
      switch (status) {
        case 200 -> success(result);
        case 401 -> error(result, 401, "INVALID_SIGNUP_TOKEN");
        case 409 -> error(result, 409, "CONCURRENT_REQUEST_CONFLICT");
        default -> throw new AssertionError("예상하지 않은 가입 응답 " + status);
      }
    }
    assertDefaultSettings(id);
    assertThat(countAgreements(id)).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(id)).isOne();
  }

  @Test
  @DisplayName("BE-06-1: 닉네임만 변경하면 기존 이미지는 유지된다")
  void be061UpdatesNicknameOnly() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = edit(account, "{\"nickname\":\"매일공부\"}");

    // then
    emptySuccess(response);
    assertThat(getProfile(account).path("nickname").asText()).isEqualTo("매일공부");
    assertThat(getUser(account.userId()).getProfileImage()).isEqualTo(DEFAULT_IMAGE);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-06-1: 기본 이미지로 복원하면 이전 업로드만 정리한다")
  void be061RestoresDefaultImage() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();
    emptySuccess(edit(account, "{\"nickname\":null}", png()));
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");

    // when
    ResultActions response = edit(account, "{\"resetProfileImage\":true}");

    // then
    emptySuccess(response);
    assertThat(getProfile(account).path("profileImageUrl").asText()).isEqualTo(DEFAULT_IMAGE);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isNull();
    verify(images).delete("qa-new");
  }

  @DisplayName("BE-06-2: 변경 항목이 없거나 타입이 잘못되면 수정을 거부한다")
  @ParameterizedTest(name = "BE-06-2: {0}")
  @MethodSource("badEditCases")
  void be062RejectsInvalidProfileUpdate(String scenario, String body) throws Exception {
    // given
    TestAccount account = createAccount();
    JsonNode before = getProfile(account);

    // when
    ResultActions response = edit(account, body);

    // then
    error(response, 400, INVALID);
    assertThat(getProfile(account)).isEqualTo(before);
    verifyNoInteractions(images);
  }

  private static Stream<Arguments> badEditCases() {
    return Stream.of(
        Arguments.of("변경할 항목이 없으면 프로필 수정을 거부한다", "{}"),
        Arguments.of("닉네임이 숫자면 프로필 수정을 거부한다", "{\"nickname\":1}"),
        Arguments.of("닉네임이 논리값이면 프로필 수정을 거부한다", "{\"nickname\":false}"),
        Arguments.of("닉네임만 빈 값이면 프로필 수정을 거부한다", "{\"nickname\":null}"),
        Arguments.of("복원 값이 문자열이면 프로필 수정을 거부한다", "{\"resetProfileImage\":\"true\"}"),
        Arguments.of("복원 값이 숫자면 프로필 수정을 거부한다", "{\"resetProfileImage\":1}"),
        Arguments.of("복원 값만 거짓이면 프로필 수정을 거부한다", "{\"resetProfileImage\":false}"),
        Arguments.of("복원 값만 빈 값이면 프로필 수정을 거부한다", "{\"resetProfileImage\":null}"));
  }

  @Test
  @DisplayName("BE-06-2: 이미지 등록과 기본 이미지 복원을 함께 요청하면 거부한다")
  void be062ResetWithFile() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = edit(account, "{\"resetProfileImage\":true}", png());

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-06-2: 프로필을 수정해도 다른 회원의 정보는 유지된다")
  void be062IsolateOwner() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherAccount = createAccount();
    JsonNode before = getProfile(otherAccount);

    // when
    ResultActions response = edit(account, "{\"nickname\":\"수정성공\"}");

    // then
    emptySuccess(response);
    assertThat(getProfile(otherAccount)).isEqualTo(before);
    assertThat(getProfile(account).path("nickname").asText()).isEqualTo("수정성공");
  }

  @Test
  @DisplayName("BE-07-1: 내 프로필을 조회해도 회원 정보와 동의 이력은 그대로다")
  void be071ReadProfile() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    // when
    JsonNode responseBody = getProfile(account);

    // then
    assertThat(responseBody.path("nickname").asText()).isEqualTo(before.getNickname());
    assertThat(responseBody.path("provider").asText()).isEqualTo("GOOGLE");
    assertThat(responseBody.path("profileImageUrl").asText()).isEqualTo(DEFAULT_IMAGE);
    assertThat(responseBody.has("profileImagePublicId")).isFalse();
    assertThat(getUser(account.userId()).getUpdatedAt()).isEqualTo(before.getUpdatedAt());
    assertThat(countAgreements(account.userId())).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(account.userId())).isOne();
  }

  @Test
  @DisplayName("BE-07-2: 토큰이 유효해도 삭제된 세션으로는 프로필을 볼 수 없다")
  void be072RemovedSession() throws Exception {
    // given
    TestAccount account = createAccount();
    emptySuccess(request(account, post(AUTH + "logout")));

    // when
    ResultActions response = request(account, get(PROFILE));

    // then
    error(response, 401, INVALID_ACCESS);
  }

  @Test
  @DisplayName("BE-07-3: 기기별 푸시 버전을 구분하고 회원 ID와 토큰을 숨긴다")
  void be073PushVersions() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String version = registrationVersion(account, "a".repeat(22), null);
    assertThat(version).isNotBlank();

    // when
    JsonNode responseBody = getProfile(account);

    // then
    assertThat(responseBody.path("pushRegistrationVersion").asText()).isEqualTo(version);
    assertThat(getProfile(otherDevice).path("pushRegistrationVersion").isNull()).isTrue();
    assertThat(
            responseBody.has("userId")
                || responseBody.has("accessToken")
                || responseBody.has("refreshToken"))
        .isFalse();
  }

  private ResultActions checkNickname(TestAccount account, String name) throws Exception {
    return request(account, get(AUTH + "nickname").param("nickname", name));
  }

  @Test
  @DisplayName("BE-34-1: 새 닉네임과 본인 닉네임은 사용 가능하며 조회만으로 예약되지 않는다")
  void be341OwnName() throws Exception {
    // given
    TestAccount account = createAccount();
    String name = getUser(account.userId()).getNickname();

    // when
    JsonNode current = success(checkNickname(account, name));
    JsonNode unused = success(checkNickname(account, "새로운이름"));

    // then
    assertThat(current.at("/data/isAvailable").asBoolean()).isTrue();
    assertThat(unused.at("/data/isAvailable").asBoolean()).isTrue();
    assertThat(getUser(account.userId()).getNickname()).isEqualTo(name);
  }

  @Test
  @DisplayName("BE-34-2: 다른 회원의 닉네임은 대소문자가 달라도 중복이다")
  void be342TakenName() throws Exception {
    // given
    TestAccount account = createAccount();
    String name =
        getUser(createAccount().userId()).getNickname().toUpperCase(java.util.Locale.ROOT);

    // when
    JsonNode availability = success(checkNickname(account, name)).at("/data/isAvailable");

    // then
    assertThat(availability.isBoolean()).isTrue();
    assertThat(availability.booleanValue()).isFalse();
  }

  @DisplayName("BE-34-2: 닉네임 형식이 올바르지 않으면 조회를 거부한다")
  @ParameterizedTest(name = "BE-34-2: {0}")
  @MethodSource("invalidNameCases")
  void be342RejectsInvalidNickname(String scenario, String name) throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = checkNickname(account, name);

    // then
    error(response, 400, "INVALID_NICKNAME");
  }

  private static Stream<Arguments> invalidNameCases() {
    return Stream.of(
        Arguments.of("한 글자 닉네임은 사용할 수 없다", "가"),
        Arguments.of("13글자 닉네임은 사용할 수 없다", "abcdefghijklM"),
        Arguments.of("공백을 포함한 닉네임은 사용할 수 없다", "공 부"),
        Arguments.of("특수문자가 포함된 닉네임은 사용할 수 없다", "공부!"));
  }

  @Test
  @DisplayName("BE-EDGE-22: 기존 닉네임을 그대로 보내면 변경 없이 성공한다")
  void beEdge22KeepName() throws Exception {
    // given
    TestAccount account = createAccount();
    String name = getUser(account.userId()).getNickname();

    // when
    ResultActions response =
        edit(account, objectMapper.createObjectNode().put("nickname", name).toString());

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getNickname()).isEqualTo(name);
  }

  @Test
  @DisplayName("BE-EDGE-22: 두 회원이 같은 닉네임을 선점하면 한 명만 저장된다")
  void beEdge22AllowsOnlyOneConcurrentNicknameUpdate() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherAccount = createAccount();
    List<TestAccount> owners = List.of(account, otherAccount);
    List<User> before = List.of(getUser(account.userId()), getUser(otherAccount.userId()));
    String body = "{\"nickname\":\"공동이름\"}";

    // when
    List<ResultActions> results =
        runConcurrently(() -> edit(account, body), () -> edit(otherAccount, body));

    // then
    assertThat(results)
        .extracting(r -> r.andReturn().getResponse().getStatus())
        .containsExactlyInAnyOrder(200, 409);
    for (int i = 0; i < results.size(); i++) {
      ResultActions result = results.get(i);
      TestAccount owner = owners.get(i);
      if (result.andReturn().getResponse().getStatus() == 409) {
        error(result, 409, "DUPLICATE_NICKNAME");
        assertNoProfileChanges(owner, before.get(i));
      } else {
        emptySuccess(result);
        assertThat(getUser(owner.userId()).getNickname()).isEqualTo("공동이름");
      }
    }
    assertThat(
            List.of(
                getUser(account.userId()).getNickname(),
                getUser(otherAccount.userId()).getNickname()))
        .containsOnlyOnce("공동이름");
  }

  @Test
  @DisplayName("BE-EDGE-22: 이미 사용 중인 닉네임으로 가입하면 가입 대기 상태를 유지한다")
  void beEdge22TakenOnSignup() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    String taken = getUser(createAccount().userId()).getNickname();

    // when
    ResultActions response = signup(token, taken);

    // then
    error(response, 409, "DUPLICATE_NICKNAME");
    assertPendingUnchanged(id);
  }

  @Test
  @DisplayName("BE-EDGE-22: 프로필 저장 잠금이 충돌하면 동시 요청 오류를 반환한다")
  void beEdge22LockFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    doThrow(new org.springframework.dao.CannotAcquireLockException("QA"))
        .when(commands)
        .updateProfile(eq(account.userId()), eq("잠금검증"), any());

    // when
    ResultActions response = edit(account, "{\"nickname\":\"잠금검증\"}");

    // then
    error(response, 409, "CONCURRENT_REQUEST_CONFLICT");
  }

  private static final String PNG =
      "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAFElEQVR42mNkZGKOYmBgYGBi"
          + "gAIABYAAZFpnDFwAAAAASUVORK5CYII=";

  private static final String JPEG =
      "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRof"
          + "Hh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwh"
          + "MjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAAR"
          + "CAACAAIDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAf/xAAUEAEAAAAAAAAAAAAA"
          + "AAAAAAAA/8QAFAEBAAAAAAAAAAAAAAAAAAAAAf/EABQRAQAAAAAAAAAAAAAAAAAAAAD/2gAM"
          + "AwEAAhEDEQA/AICAQ//Z";

  private static final String WEBP =
      "UklGRkQAAABXRUJQVlA4WAoAAAAQAAAAAQAAAQAAQUxQSAUAAAAAWlpaWgBWUDggGAAAADAB"
          + "AJ0BKgIAAgABQCYlpAADcAD+/SBQAA==";

  private static final String APNG =
      "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAACGFjVEwAAAACAAAAAPONk3AA"
          + "AAAaZmNUTAAAAAAAAAACAAAAAgAAAAAAAAAAAAEACgAA6FTcAAAAABRJREFUeJxjZGRijmJg"
          + "YGBgYoACAAWAAGSKs+tnAAAAGmZjVEwAAAABAAAAAgAAAAIAAAAAAAAAAAABAAoAAHMnNtQA"
          + "AAAYZmRBVAAAAAJ4nGP8z8Dwn4GBgYGJAQoAHxcCApIuPqgAAAAASUVORK5CYII=";

  private static final String AWEBP =
      "UklGRrwAAABXRUJQVlA4WAoAAAASAAAAAQAAAQAAQU5JTQYAAAAAAAAAAABBTk1GPgAAAAAA"
          + "AAAAAAEAAAEAAGQAAAJBTFBIBQAAAABaWlpaAFZQOCAYAAAAMAEAnQEqAgACAAFAJiWkAANw"
          + "AP79IFAAQU5NRkoAAAAAAAAAAAABAAABAABkAAAAVlA4IDIAAAA0AQCdASoCAAIAAAAmJaAA"
          + "A3AA/vLrf//5sD/28/8EegH//9Lg//6XB//0uD/0pAAAAA==";

  private static final String WIDE =
      "iVBORw0KGgoAAAANSUhEUgAAEAEAAAACCAYAAAA3d3LsAAAAP0lEQVR42u3QNwEAAAgAIEdL"
          + "+wcxhh4QgczqCQAAAAAAAAAAAAAAAAAAAOBcKQAAAAAAAAAAAAAAAAAAAIAfFoVHAGTXaeRB"
          + "AAAAAElFTkSuQmCC";

  private static final String LIMIT =
      "iVBORw0KGgoAAAANSUhEUgAAEAAAAAACCAYAAADYtRnSAAAAP0lEQVR42u3QQQEAAAQEMEdL"
          + "/YOI4bNFWNKzBQAAAAAAAAAAAAAAAAAAALxqBQAAAAAAAAAAAAAAAAAAAPDvAIIvAGRoaCVK"
          + "AAAAAElFTkSuQmCC";

  private MockMultipartFile image(String format, String encoded) {
    return new MockMultipartFile(
        "file", "qa." + format, "image/" + format, Base64.getDecoder().decode(encoded));
  }

  private MockMultipartFile png() {
    return image("png", PNG);
  }

  private void stubImageUpload() throws IOException {
    when(images.upload(any(byte[].class)))
        .thenReturn(new UploadedImage("https://example.com/new.png", "qa-new"));
  }

  @Test
  @DisplayName("BE-EDGE-20: 업로드가 실패하면 기존 프로필을 유지한다")
  void beEdge20UploadFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    JsonNode before = getProfile(account);
    when(images.upload(any(byte[].class))).thenThrow(new IOException("QA"));

    // when
    ResultActions response = edit(account, "{}", png());

    // then
    error(response, 500, "IMAGE_UPLOAD_FAILED");
    assertThat(getProfile(account)).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-EDGE-20: 동의 저장이 실패하면 가입을 롤백하고 새 이미지를 삭제한다")
  void beEdge20RollbackConsent() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    stubImageUpload();
    doThrow(new IllegalStateException("QA")).when(agreementStore).flush();

    // when
    ResultActions response = signup(token, "동의실패", png());

    // then
    error(response, 500, INTERNAL);
    assertPendingUnchanged(id);
    verify(images).delete("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-20: 프로필 저장이 실패하면 새 이미지만 정리한다")
  void beEdge20RollbackEdit() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    stubImageUpload();
    JsonNode before = getProfile(account);
    doThrow(new IllegalStateException("QA"))
        .when(commands)
        .updateProfile(eq(account.userId()), any(), any());

    // when
    ResultActions response = edit(account, "{\"nickname\":\"저장실패\"}", png());

    // then
    error(response, 500, INTERNAL);
    assertNoProfileChanges(account, original);
    verify(images, never()).delete("qa-old");
    verify(images).delete("qa-new");
    assertThat(getProfile(account)).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-EDGE-20: 가입 후 토큰 발급이 실패해도 재로그인으로 복구한다")
  void beEdge20RecoversLoginAfterTokenIssuanceFailure() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    doThrow(new IllegalStateException("QA"))
        .doCallRealMethod()
        .when(refreshTokens)
        .issue(anyLong(), any());

    // when
    ResultActions response = signup(token, "재로그인");

    // then
    error(response, 500, INTERNAL);
    assertThat(getUser(id).getAccountStatus().name()).isEqualTo("ACTIVE");
    assertDefaultSettings(id);
    assertThat(countAgreements(id)).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(id)).isZero();
    stubSocialIdentity("qa-" + id);
    assertThat(success(login(SocialProvider.GOOGLE, "retry")).at("/data/accessToken").asText())
        .isNotBlank();
  }

  @Test
  @DisplayName("BE-EDGE-20: 이전 파일 삭제가 실패해도 기본 이미지 복원은 유지된다")
  void beEdge20CleanupFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();
    emptySuccess(edit(account, "{}", png()));
    doThrow(new IOException("QA")).when(images).delete("qa-new");

    // when
    ResultActions response = edit(account, "{\"resetProfileImage\":true}");

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImage()).isEqualTo(DEFAULT_IMAGE);
    verify(images).delete("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 투명 PNG 등록에 성공한다")
  void beEdge23AcceptPng() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();

    // when
    ResultActions response = edit(account, "{}", image("png", PNG));

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 정적 JPEG 등록에 성공한다")
  void beEdge23AcceptJpeg() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();

    // when
    ResultActions response = edit(account, "{}", image("jpeg", JPEG));

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 투명 WebP 등록에 성공한다")
  void beEdge23AcceptWebp() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();

    // when
    ResultActions response = edit(account, "{}", image("webp", WEBP));

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 가로 4096픽셀 이미지 등록에 성공한다")
  void beEdge23AcceptLimit() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();

    // when
    ResultActions response = edit(account, "{}", image("png", LIMIT));

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 빈 파일 등록을 거부한다")
  void beEdge23RejectsEmptyImage() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 400, "INVALID_IMAGE_FILE");
  }

  @Test
  @DisplayName("BE-EDGE-23: 본문이 손상된 PNG 등록을 거부한다")
  void beEdge23RejectsCorruptPng() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = image("png", PNG.substring(0, 16));

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 400, "INVALID_IMAGE_FILE");
  }

  @Test
  @DisplayName("BE-EDGE-23: 가로 4097픽셀 이미지 등록을 거부한다")
  void beEdge23RejectsOversizedWidth() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = image("png", WIDE);

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 400, "INVALID_IMAGE_FILE");
  }

  @Test
  @DisplayName("BE-EDGE-23: 애니메이션 PNG 등록을 거부한다")
  void beEdge23RejectsAnimatedPng() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = image("png", APNG);

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 415, "UNSUPPORTED_IMAGE_FORMAT");
  }

  @Test
  @DisplayName("BE-EDGE-23: 애니메이션 WebP 등록을 거부한다")
  void beEdge23RejectsAnimatedWebp() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = image("webp", AWEBP);

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 415, "UNSUPPORTED_IMAGE_FORMAT");
  }

  @Test
  @DisplayName("BE-EDGE-23: 내용과 확장자가 다른 이미지 등록을 거부한다")
  void beEdge23RejectsWrongExtension() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = image("jpeg", PNG);

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 415, "UNSUPPORTED_IMAGE_FORMAT");
  }

  @Test
  @DisplayName("BE-EDGE-23: 실제 형식과 MIME이 다른 이미지 등록을 거부한다")
  void beEdge23RejectsWrongMimeType() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/jpeg", png().getBytes());

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 415, "UNSUPPORTED_IMAGE_FORMAT");
  }

  @Test
  @DisplayName("BE-EDGE-23: 5MiB를 1바이트 초과한 이미지 등록을 거부한다")
  void beEdge23RejectsLargeFile() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());
    MockMultipartFile file =
        new MockMultipartFile("file", "a.png", "image/png", pngBytes(MAX_IMAGE_BYTES + 1));

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    assertRejectedImage(account, original, response, 413, "IMAGE_FILE_TOO_LARGE");
  }

  @Test
  @DisplayName("BE-EDGE-23: 이미지 두 개를 한 번에 전송하면 등록을 거부한다")
  void beEdge23TwoFiles() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);
    User original = getUser(account.userId());

    // when
    ResultActions response = edit(account, "{}", png(), png());

    // then
    assertRejectedImage(account, original, response, 400, "INVALID_IMAGE_FILE");
  }

  @Test
  @DisplayName("BE-EDGE-23: 가입할 때 정확히 5MiB인 PNG를 허용한다")
  void beEdge23ExactSize() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    stubImageUpload();
    byte[] bytes = pngBytes(MAX_IMAGE_BYTES);

    // when
    ResultActions response =
        signup(token, "용량경계", new MockMultipartFile("file", "a.png", "image/png", bytes));

    // then
    success(response);
    assertThat(getUser(id).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 프로필 JSON 부분을 일반 텍스트로 보내면 거부한다")
  void beEdge23WrongPart() throws Exception {
    // given
    TestAccount account = createAccount();
    MockMultipartFile part =
        new MockMultipartFile("request", "", "text/plain", "{}".getBytes(StandardCharsets.UTF_8));

    // when
    ResultActions response = request(account, multipart(HttpMethod.PATCH, PROFILE_EDIT).file(part));

    // then
    error(response, 415, INVALID);
  }

  @Test
  @DisplayName("BE-EDGE-21: 필수 현행 문서가 없으면 가입 정보가 저장되지 않는다")
  void beEdge21MissingCurrent() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    long version = currentTermsVersion();
    try {
      jdbcTemplate.update(
          "UPDATE document_versions SET is_current = FALSE WHERE document_versions_id = ?",
          version);

      // when
      ResultActions response = signup(token, "현행문서");

      // then
      error(response, 500, INTERNAL);
      assertPendingUnchanged(id);
    } finally {
      jdbcTemplate.update(
          "UPDATE document_versions SET is_current = TRUE WHERE document_versions_id = ?", version);
    }
  }

  @Test
  @DisplayName("BE-EDGE-21: 승인된 현행 문서는 시행일이 미래여도 가입에 적용한다")
  void beEdge21FutureDocument() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    long version = currentTermsVersion();
    java.sql.Date original =
        jdbcTemplate.queryForObject(
            "SELECT effective_date FROM document_versions WHERE document_versions_id = ?",
            java.sql.Date.class,
            version);
    try {
      jdbcTemplate.update(
          "UPDATE document_versions SET effective_date = ? WHERE document_versions_id = ?",
          now().toLocalDate().plusYears(1),
          version);

      // when
      ResultActions response = signup(token, "시행일검증");

      // then
      success(response);
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT COUNT(*) FROM user_agreement WHERE users_id = ? AND document_versions_id = ?",
                  Integer.class,
                  id,
                  version))
          .isOne();
    } finally {
      jdbcTemplate.update(
          "UPDATE document_versions SET effective_date = ? WHERE document_versions_id = ?",
          original,
          version);
    }
  }

  @Test
  @DisplayName("BE-EDGE-22: 분리된 한글 자모를 완성형으로 저장한다")
  void beEdge22NormalizedName() throws Exception {
    // given
    TestAccount account = createAccount();
    String raw = java.text.Normalizer.normalize("한글공부", java.text.Normalizer.Form.NFD);

    // when
    ResultActions response =
        edit(account, objectMapper.createObjectNode().put("nickname", raw).toString());

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getNickname()).isEqualTo("한글공부");
  }

  @Test
  @DisplayName("BE-34-2: 금칙어가 포함된 닉네임은 형식 오류로 거부한다")
  void be342BannedName() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = checkNickname(account, "ADMIN3");

    // then
    error(response, 400, "INVALID_NICKNAME");
  }

  @Test
  @DisplayName("BE-EDGE-23: 가입 이미지가 5MiB를 넘으면 동의를 저장하지 않는다")
  void beEdge23SignupTooLarge() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);
    MockMultipartFile file =
        new MockMultipartFile("file", "qa.png", "image/png", pngBytes(MAX_IMAGE_BYTES + 1));

    // when
    ResultActions response = signup(token, "용량제한", file);

    // then
    error(response, 413, "IMAGE_FILE_TOO_LARGE");
    assertPendingUnchanged(id);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-06-1: 닉네임 수정과 기본 이미지 복원을 한 번에 반영한다")
  void be061RenameAndReset() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();
    emptySuccess(edit(account, "{}", png()));

    // when
    ResultActions response = edit(account, "{\"nickname\":\"하루공부\",\"resetProfileImage\":true}");

    // then
    emptySuccess(response);
    assertThat(getProfile(account).path("nickname").asText()).isEqualTo("하루공부");
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isNull();
    verify(images).delete("qa-new");
  }

  @Test
  @DisplayName("BE-07-1: 소셜 로그인에 제공된 이메일이 본인 조회 결과와 일치한다")
  void be071VerifiedEmail() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    success(login(SocialProvider.GOOGLE, "email"));

    // when
    JsonNode profile = getProfile(account);

    // then
    assertThat(profile.path("email").asText()).isEqualTo("qa@example.com");
    assertThat(profile.has("providerSubject")).isFalse();
    assertThat(profile.has("profileImagePublicId")).isFalse();
  }

  @Test
  @DisplayName("BE-07-3: 푸시 등록·교체·해제는 해당 기기의 버전에만 반영된다")
  void be073RegistrationCycle() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String otherVersion = registrationVersion(otherDevice, "b".repeat(22), null);
    assertThat(getProfile(account).path("pushRegistrationVersion").isNull()).isTrue();

    // when
    String initial = registrationVersion(account, "c".repeat(22), null);
    JsonNode registered = getProfile(account);
    clock.set(clock.instant().plusSeconds(2));
    String changed = registrationVersion(account, "d".repeat(22), initial);
    JsonNode changedProfile = getProfile(account);
    clock.set(clock.instant().plusSeconds(2));
    String cleared = registrationVersion(account, null, changed);
    JsonNode clearedProfile = getProfile(account);

    // then
    assertThat(initial).isNotBlank();
    assertThat(changed).isNotBlank().isNotEqualTo(initial);
    assertThat(cleared).isNotBlank().isNotEqualTo(changed);
    assertThat(registered.path("pushRegistrationVersion").asText()).isEqualTo(initial);
    assertThat(changedProfile.path("pushRegistrationVersion").asText()).isEqualTo(changed);
    assertThat(clearedProfile.path("pushRegistrationVersion").asText()).isEqualTo(cleared);
    assertThat(getProfile(otherDevice).path("pushRegistrationVersion").asText())
        .isEqualTo(otherVersion);
  }

  @Test
  @DisplayName("BE-07-2: 만료된 인증 토큰으로는 프로필 조회 요청이 거부된다")
  void be072ExpiredAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());
    clock.set(clock.instant().plusSeconds(ACCESS_TTL_SECONDS + 1));

    // when
    ResultActions response =
        mockMvc.perform(get(PROFILE).header("Authorization", "Bearer " + account.accessToken()));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-06-2: 만료된 인증 토큰으로는 프로필 변경 요청이 거부된다")
  void be062ExpiredAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());
    clock.set(clock.instant().plusSeconds(ACCESS_TTL_SECONDS + 1));

    // when
    ResultActions response =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PROFILE_EDIT)
                .file(
                    new MockMultipartFile(
                        "request",
                        "",
                        "application/json",
                        "{\"nickname\":\"새닉네임\"}".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization", "Bearer " + account.accessToken()));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-07-2: 서명이 잘못된 인증 토큰으로는 프로필 조회 요청이 거부된다")
  void be072InvalidAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    String signed = account.accessToken();
    int start = signed.lastIndexOf('.') + 1;
    String invalid =
        signed.substring(0, start)
            + (signed.charAt(start) == 'A' ? "B" : "A")
            + signed.substring(start + 1);

    // when
    ResultActions response =
        mockMvc.perform(get(PROFILE).header("Authorization", "Bearer " + invalid));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-06-2: 서명이 잘못된 인증 토큰으로는 프로필 변경 요청이 거부된다")
  void be062InvalidAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    String signed = account.accessToken();
    int start = signed.lastIndexOf('.') + 1;
    String invalid =
        signed.substring(0, start)
            + (signed.charAt(start) == 'A' ? "B" : "A")
            + signed.substring(start + 1);

    // when
    ResultActions response =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PROFILE_EDIT)
                .file(
                    new MockMultipartFile(
                        "request",
                        "",
                        "application/json",
                        "{\"nickname\":\"새닉네임\"}".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization", "Bearer " + invalid));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-07-2: 누락된 인증 토큰으로는 프로필 조회 요청이 거부된다")
  void be072MissingAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    // when
    ResultActions response = mockMvc.perform(get(PROFILE));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-06-2: 누락된 인증 토큰으로는 프로필 변경 요청이 거부된다")
  void be062MissingAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    // when
    ResultActions response =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PROFILE_EDIT)
                .file(
                    new MockMultipartFile(
                        "request",
                        "",
                        "application/json",
                        "{\"nickname\":\"새닉네임\"}".getBytes(StandardCharsets.UTF_8))));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-34-1: 가입 대기 회원도 닉네임을 확인할 수 있고 이름은 예약되지 않는다")
  void be341PendingNickname() throws Exception {
    // given
    String userId = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(userId);

    // when
    ResultActions response =
        mockMvc.perform(
            get(AUTH + "nickname")
                .param("nickname", "매일학습")
                .header("Authorization", "Bearer " + token));

    // then
    assertThat(success(response).at("/data/isAvailable").asBoolean()).isTrue();
    assertPendingUnchanged(userId);
  }

  @Test
  @DisplayName("BE-34-2: 다른 제공자의 정지 계정도 닉네임을 계속 점유한다")
  void be342BannedOwner() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createActiveAccount(SocialProvider.KAKAO);
    jdbcTemplate.update(
        "UPDATE users SET nickname = ?, account_status = 'BAN' WHERE users_id = ?",
        "Tomo123",
        other.userId());

    // when
    ResultActions original = checkNickname(account, "Tomo123");
    ResultActions folded = checkNickname(account, "tomo123");

    // then
    assertThat(success(original).at("/data/isAvailable").asBoolean(true)).isFalse();
    assertThat(success(folded).at("/data/isAvailable").asBoolean(true)).isFalse();
  }

  @Test
  @DisplayName("BE-EDGE-21: 승인 문서 대신 초안만 남으면 가입을 중단한다")
  void beEdge21DraftDocument() throws Exception {
    // given
    String userId = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(userId);
    long version = currentTermsVersion();

    // when
    ResultActions response;
    try {
      jdbcTemplate.update(
          "UPDATE document_versions SET is_current = FALSE, publication_status = 'DRAFT' WHERE document_versions_id = ?",
          version);
      response = signup(token, "초안검증");
    } finally {
      jdbcTemplate.update(
          "UPDATE document_versions SET publication_status = 'APPROVED', is_current = TRUE WHERE document_versions_id = ?",
          version);
    }

    // then
    error(response, 500, INTERNAL);
    verify(documents)
        .findCurrentApproved(AgreementType.TERMS_AGREED, DocumentPublicationStatus.APPROVED);
    assertPendingUnchanged(userId);
  }

  @Test
  @DisplayName("BE-06-1: 닉네임과 이미지를 함께 변경하면 두 값이 모두 저장된다")
  void be061UpdateBoth() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();

    // when
    ResultActions response =
        edit(account, "{\"nickname\":\"매일학습\",\"resetProfileImage\":null}", png());

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getNickname()).isEqualTo("매일학습");
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
    assertThat(getProfile(account).path("profileImageUrl").asText())
        .isEqualTo("https://example.com/new.png");
  }

  @Test
  @DisplayName("BE-EDGE-20: 가입 롤백 후 보상 삭제도 실패하면 가입 대기 상태를 유지한다")
  void beEdge20CompensationFailure() throws Exception {
    // given
    String userId = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(userId);
    stubImageUpload();
    doThrow(new IllegalStateException("QA")).when(agreementStore).flush();
    doThrow(new IOException("QA")).when(images).delete("qa-new");

    // when
    ResultActions response = signup(token, "보상검증", png());

    // then
    error(response, 500, INTERNAL);
    verify(images).delete("qa-new");
    assertPendingUnchanged(userId);
  }

  @Test
  @DisplayName("BE-EDGE-20: 프로필 교체 시 다른 회원이 사용하는 이전 이미지를 보존한다")
  void beEdge20SharedAsset() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount control = createAccount();
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id IN (?, ?)",
        "qa-old",
        "https://example.com/old.png",
        account.userId(),
        control.userId());
    stubImageUpload();

    // when
    ResultActions response = edit(account, "{}", png());

    // then
    emptySuccess(response);
    verify(images, never()).delete("qa-old");
    assertThat(getUser(control.userId()).getProfileImagePublicId()).isEqualTo("qa-old");
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-EDGE-23: 가입 요청을 일반 텍스트로 전송하면 거부한다")
  void beEdge23WrongPostType() throws Exception {
    // given
    String userId = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(userId);

    // when
    ResultActions response =
        mockMvc.perform(
            post(PROFILE_EDIT)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.TEXT_PLAIN)
                .content("{}"));

    // then
    error(response, 415, INVALID);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-EDGE-23: 수정 요청을 일반 텍스트로 전송하면 거부한다")
  void beEdge23WrongPatchType() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response =
        mockMvc.perform(
            patch(PROFILE_EDIT)
                .header("Authorization", "Bearer " + account.accessToken())
                .contentType(MediaType.TEXT_PLAIN)
                .content("{}"));

    // then
    error(response, 415, INVALID);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-EDGE-23: 프로필 수정 시에도 정확히 5MiB인 PNG를 허용한다")
  void beEdge23PngLimit() throws Exception {
    // given
    TestAccount account = createAccount();
    stubImageUpload();
    MockMultipartFile file =
        new MockMultipartFile("file", "qa.png", "image/png", pngBytes(MAX_IMAGE_BYTES));

    // when
    ResultActions response = edit(account, "{}", file);

    // then
    emptySuccess(response);
    assertThat(getUser(account.userId()).getProfileImagePublicId()).isEqualTo("qa-new");
  }

  @Test
  @DisplayName("BE-04-1: 이미지를 첨부해 가입하면 승인 문서 세 건과 이미지가 함께 저장된다")
  void be041UploadedProfile() throws Exception {
    // given
    String userId = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(userId);
    stubImageUpload();

    // when
    ResultActions response = signup(token, "회원가입", png());

    // then
    JsonNode result = success(response).path("data");
    assertThat(result.at("/user/profileImageUrl").asText())
        .isEqualTo("https://example.com/new.png");
    assertThat(getUser(userId).getProfileImagePublicId()).isEqualTo("qa-new");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT v.document_type) FROM user_agreement a JOIN document_versions v "
                    + "ON a.document_versions_id = v.document_versions_id WHERE a.users_id = ? "
                    + "AND a.agreed_yn = '1' AND v.is_current = TRUE AND v.publication_status = 'APPROVED'",
                Integer.class,
                userId))
        .isEqualTo(REQUIRED_AGREEMENTS);
    assertDefaultSettings(userId);
    assertThat(countSessions(userId)).isOne();
  }

  private long currentTermsVersion() {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT document_versions_id FROM document_versions WHERE document_type = ? "
                + "AND is_current = TRUE AND publication_status = 'APPROVED'",
            Long.class,
            AgreementType.TERMS_AGREED.name()));
  }

  @Test
  @DisplayName("BE-EDGE-21: 현행 약관을 미승인 초안으로 바꾸면 DB가 변경을 거부한다")
  void beEdge21RejectsCurrentDraft() {
    // given
    long version = currentTermsVersion();

    // when
    Throwable failure;
    try {
      failure =
          catchThrowable(
              () ->
                  jdbcTemplate.update(
                      "UPDATE document_versions SET publication_status = 'DRAFT' "
                          + "WHERE document_versions_id = ?",
                      version));
    } finally {
      jdbcTemplate.update(
          "UPDATE document_versions SET publication_status = 'APPROVED' "
              + "WHERE document_versions_id = ?",
          version);
    }

    // then
    assertThat(failure)
        .isInstanceOf(DataAccessException.class)
        .hasStackTraceContaining("chk_document_versions_current_approved");
    assertThat(currentTermsVersion()).isEqualTo(version);
  }

  @Test
  @DisplayName("BE-07-3: 알림 설정을 변경하면 두 기기에 같은 설정과 각 기기의 등록 버전이 표시된다")
  void be073SharesSettingsAcrossDevices() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    String version = registrationVersion(second, "s".repeat(22), null);
    assertThat(version).isNotBlank();
    assertDefaultSettings(account.userId());
    JsonNode before = getProfile(account);
    assertThat(before.path("notificationEnabled").booleanValue()).isTrue();
    assertThat(before.path("pushEnabled").booleanValue()).isFalse();

    // when
    settings.updateSettings(account.userId(), false, true);
    JsonNode firstProfile = getProfile(account);
    JsonNode secondProfile = getProfile(second);

    // then
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_settings WHERE users_id = ? "
                    + "AND todo_enabled_yn = '0' AND push_enabled_at IS NOT NULL",
                Integer.class,
                account.userId()))
        .isOne();
    for (JsonNode profile : List.of(firstProfile, secondProfile)) {
      assertThat(profile.path("notificationEnabled").booleanValue()).isFalse();
      assertThat(profile.path("pushEnabled").booleanValue()).isTrue();
    }
    assertThat(firstProfile.path("pushRegistrationVersion").isNull()).isTrue();
    assertThat(secondProfile.path("pushRegistrationVersion").asText()).isEqualTo(version);
  }

  private void useExistingImage(TestAccount account) {
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-old",
        "https://example.com/old.png",
        account.userId());
  }

  private void assertRejectedImage(
      TestAccount account, User original, ResultActions response, int status, String code)
      throws Exception {
    error(response, status, code);
    assertNoProfileChanges(account, original);
    verifyNoInteractions(images);
  }

  private byte[] pngBytes(int size) {
    byte[] image = Base64.getDecoder().decode(PNG);
    int end = image.length - 12;
    int payload = size - image.length - 12;
    ByteBuffer result = ByteBuffer.allocate(size);
    result.put(image, 0, end);
    result.putInt(payload);
    result.put("qaAa".getBytes(StandardCharsets.US_ASCII));
    result.position(result.position() + payload);
    CRC32 checksum = new CRC32();
    checksum.update(result.array(), end + 4, payload + 4);
    result.putInt((int) checksum.getValue());
    result.put(image, end, 12);
    return result.array();
  }

  @DisplayName("BE-06-1: 이미지 변경 시 기존 닉네임을 유지한다")
  @ParameterizedTest(name = "BE-06-1: {0}")
  @MethodSource("imageOnlyCases")
  void be061KeepsNicknameWhenChangingImage(String scenario, String body) throws Exception {
    // given
    TestAccount account = createAccount();
    String nickname = getUser(account.userId()).getNickname();
    stubImageUpload();

    // when
    ResultActions response = edit(account, body, png());

    // then
    emptySuccess(response);
    User updated = getUser(account.userId());
    assertThat(updated.getNickname()).isEqualTo(nickname);
    assertThat(updated.getProfileImagePublicId()).isEqualTo("qa-new");
    assertThat(getProfile(account).path("nickname").asText()).isEqualTo(nickname);
  }

  private static Stream<Arguments> imageOnlyCases() {
    return Stream.of(
        Arguments.of("닉네임을 생략하면 기존 이름을 유지하고 이미지만 변경한다", "{}"),
        Arguments.of("닉네임이 null이면 기존 이름을 유지하고 이미지만 변경한다", "{\"nickname\":null}"),
        Arguments.of("기본 이미지 복원을 끄면 새 파일을 등록한다", "{\"resetProfileImage\":false}"));
  }

  @Test
  @DisplayName("BE-06-1: 기본 이미지 복원을 끄고 닉네임을 변경하면 기존 업로드를 유지한다")
  void be061KeepsUploadedImageWhenResetIsFalse() throws Exception {
    // given
    TestAccount account = createAccount();
    useExistingImage(account);

    // when
    ResultActions response = edit(account, "{\"nickname\":\"이름변경\",\"resetProfileImage\":false}");

    // then
    emptySuccess(response);
    User updated = getUser(account.userId());
    assertThat(updated.getNickname()).isEqualTo("이름변경");
    assertThat(updated.getProfileImage()).isEqualTo("https://example.com/old.png");
    assertThat(updated.getProfileImagePublicId()).isEqualTo("qa-old");
    verifyNoInteractions(images);
  }
}
