package com.tomo.user.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Google Authorization Code를 서버에 전달하는 로그인 요청.
 *
 * <p>codeVerifier는 프론트엔드에서 PKCE(S256) 인증 요청에 사용한 원본 검증값이며, Google 토큰 교환 요청에서 검증된다.
 *
 * @param authorizationCode Google에서 발급받은 인가 코드
 * @param codeVerifier 43~128자의 PKCE 원본 검증값
 * @param redirectUri 인가 요청에 사용한 전체 URI (허용 URI가 하나인 경우 생략 가능)
 */
@Schema(description = "Google 소셜 로그인 요청")
public record GoogleLoginRequest(
    @Schema(
            description = "Google 인증 완료 후 발급된 일회용 Authorization Code",
            example = "google-authorization-code",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String authorizationCode,
    @Schema(
            description =
                """
                Google PKCE(S256) 검증용 `codeVerifier`
                - 43~128자의 허용 문자로 구성
                """,
            example = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            minLength = 43,
            maxLength = 128,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String codeVerifier,
    @Schema(
            description =
                """
                인가 코드 발급에 사용한 전체 URI
                - 제공자별 허용 URI가 하나인 경우에만 생략 가능
                - 빈 문자열과 공백은 허용하지 않음
                """,
            example = "http://localhost:5173",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String redirectUri) {}
