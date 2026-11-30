package com.tomo.user.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.AccessSessionValidator;
import com.tomo.common.auth.token.AccessTokenClaims;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.auth.token.BearerTokenExtractor;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.User;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.UserRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 가입·중복 확인·프로필 변경에서 동일한 닉네임 정책과 금칙어 파일을 사용한다. */
@Service
public class NicknameService {
  private static final Pattern ALLOWED = Pattern.compile("[가-힣A-Za-z0-9]{2,12}");
  private static final String BLACKLIST = "tomo_nickname_blacklist.txt";
  private static final List<Rule> FORBIDDEN_RULES = loadBlacklist();
  private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

  private final UserRepository userRepository;
  private final SignupTokenProvider signupTokenProvider;
  private final AccessTokenProvider accessTokenProvider;
  private final AccessSessionValidator accessSessionValidator;

  /**
   * 닉네임 검증에 필요한 저장소와 인증 서비스를 주입한다.
   *
   * @param userRepository 회원 저장소
   * @param signupTokenProvider 가입 토큰 검증기
   * @param accessTokenProvider Access Token 검증기
   * @param accessSessionValidator 로그인 세션 검증기
   */
  public NicknameService(
      UserRepository userRepository,
      SignupTokenProvider signupTokenProvider,
      AccessTokenProvider accessTokenProvider,
      AccessSessionValidator accessSessionValidator) {
    this.userRepository = userRepository;
    this.signupTokenProvider = signupTokenProvider;
    this.accessTokenProvider = accessTokenProvider;
    this.accessSessionValidator = accessSessionValidator;
  }

  /**
   * NFC 정규화 및 형식·금칙어를 검증한다. 무단 trim·문자 제거를 하지 않는다.
   *
   * @param requestedNickname 사용자가 입력한 닉네임
   * @return 등록 및 DB 조회에 사용할 NFC 닉네임
   * @throws BusinessException 형식 또는 금칙어 정책 위반
   */
  public String validate(String requestedNickname) {
    if (requestedNickname == null) {
      throw new BusinessException(UserErrorCode.INVALID_NICKNAME);
    }
    String nickname = Normalizer.normalize(requestedNickname, Normalizer.Form.NFC);
    if (!ALLOWED.matcher(nickname).matches()) {
      throw new BusinessException(UserErrorCode.INVALID_NICKNAME);
    }
    String folded = nickname.toLowerCase(Locale.ROOT);
    for (Rule rule : FORBIDDEN_RULES) {
      if (rule.matches(folded)) {
        throw new BusinessException(UserErrorCode.INVALID_NICKNAME);
      }
    }
    return nickname;
  }

  /**
   * 가입·수정 시 자신의 현재 닉네임을 제외한 사용자와 중복되는지 조회한다.
   *
   * @param validNickname 이미 형식 검증한 NFC 닉네임
   * @param ownerId 중복 조회 대상에서 제외할 본인 사용자 ID
   * @return 다른 사용자가 사용 중이지 않으면 true
   */
  @Transactional(readOnly = true)
  public boolean isAvailable(String validNickname, String ownerId) {
    return !userRepository.existsByNicknameIgnoreCaseAndIdNotAndAccountStatusNot(
        validNickname, ownerId, AccountStatus.DELETE);
  }

  /**
   * Signup 또는 Access Token 소유자가 요청한 닉네임의 사용 가능 여부를 확인한다.
   *
   * @param authorization Signup 또는 Access Bearer Token 헤더
   * @param requestedNickname 중복 확인할 닉네임
   * @return 닉네임을 사용할 수 있으면 true
   * @throws BusinessException 인증·계정 상태·닉네임 검증에 실패한 경우
   */
  @Transactional(readOnly = true)
  public boolean checkAvailability(String authorization, String requestedNickname) {
    String token = BearerTokenExtractor.require(authorization, AuthErrorCode.INVALID_SIGNUP_TOKEN);
    String tokenType = readTokenTypeHint(token);
    String userId;

    if ("SIGNUP".equals(tokenType)) {
      userId = signupTokenProvider.verify(token);

      User user =
          userRepository
              .findById(userId)
              .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN));

      if (user.getAccountStatus() != AccountStatus.PENDING) {
        throw new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
      }

    } else if ("ACCESS".equals(tokenType)) {
      AccessTokenClaims claims = accessTokenProvider.verify(token);

      if (!accessSessionValidator.isValidAccessSession(claims.userId(), claims.loginSessionId())) {
        throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
      }

      userId = claims.userId();

    } else {
      throw new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
    }

    String nickname = validate(requestedNickname);
    return isAvailable(nickname, userId);
  }

  /**
   * JWT의 서명되지 않은 payload에서 토큰 종류 힌트만 읽는다.
   *
   * <p>반환값은 검증기 선택에만 사용한다. 사용자 인증에는 반드시 SignupTokenProvider 또는 AccessTokenProvider의 서명·만료 검증을 사용한다.
   *
   * @param token Bearer 접두사가 제거된 JWT
   * @return SIGNUP, ACCESS 또는 식별할 수 없는 경우 null
   */
  private static String readTokenTypeHint(String token) {
    String[] parts = token.split("\\.", -1);

    if (parts.length != 3) {
      return null;
    }

    try {
      byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
      JsonNode claims = JSON_MAPPER.readTree(payload);

      if (claims == null || !claims.isObject()) {
        return null;
      }

      JsonNode tokenType = claims.path("token_type");

      return tokenType.isTextual() ? tokenType.asText() : null;

    } catch (IOException | IllegalArgumentException exception) {
      return null;
    }
  }

  /**
   * 클래스패스의 금칙어 파일을 읽어 검증 규칙 목록을 생성한다.
   *
   * @return 변경할 수 없는 금칙어 규칙 목록
   * @throws IllegalStateException 금칙어 파일 형식이 잘못되었거나 읽을 수 없는 경우
   */
  private static List<Rule> loadBlacklist() {
    List<Rule> rules = new ArrayList<>();
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                new ClassPathResource(BLACKLIST).getInputStream(), StandardCharsets.UTF_8))) {
      String line;
      boolean first = true;
      while ((line = reader.readLine()) != null) {
        if (first) {
          first = false;
          if (!line.replace("\uFEFF", "").equals("keyword\tmatch_type")) {
            throw new IllegalStateException("닉네임 금칙어 파일 헤더 오류");
          }
          continue;
        }
        if (line.isBlank()) {
          continue;
        }
        String[] columns = line.split("\t", -1);
        if (columns.length != 2 || columns[0].isBlank()) {
          throw new IllegalStateException("닉네임 금칙어 파일 열 형식 오류");
        }
        MatchType matchType = MatchType.valueOf(columns[1]);
        rules.add(
            new Rule(
                Normalizer.normalize(columns[0], Normalizer.Form.NFC).toLowerCase(Locale.ROOT),
                matchType));
      }
    } catch (IOException | IllegalArgumentException exception) {
      throw new IllegalStateException("닉네임 금칙어 파일을 로딩할 수 없습니다.", exception);
    }
    if (rules.isEmpty()) {
      throw new IllegalStateException("닉네임 금칙어 규칙이 비어 있습니다.");
    }
    return List.copyOf(rules);
  }

  /** 금칙어의 비교 방식을 나타낸다. */
  private enum MatchType {
    EXACT,
    CONTAINS
  }

  /**
   * 금칙어와 적용할 비교 방식을 보관한다.
   *
   * @param keyword NFC 정규화 및 소문자 변환을 마친 금칙어
   * @param matchType 완전 일치 또는 포함 비교 방식
   */
  private record Rule(String keyword, MatchType matchType) {

    /**
     * 닉네임이 금칙어 규칙에 해당하는지 확인한다.
     *
     * @param nickname 검증할 소문자 닉네임
     * @return 금칙어 규칙과 일치하면 true
     */
    private boolean matches(String nickname) {
      return matchType == MatchType.EXACT ? nickname.equals(keyword) : nickname.contains(keyword);
    }
  }
}
