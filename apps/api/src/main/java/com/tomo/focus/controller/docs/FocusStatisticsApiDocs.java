package com.tomo.focus.controller.docs;

import com.tomo.common.openapi.OpenApiConfig;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.focus.dto.response.FocusStatisticsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;

/** 기간별 집중 통계 API 명세 */
@Tag(name = "Focus Statistics", description = "일·주·월별 확정 순공시간 통계")
public interface FocusStatisticsApiDocs {
  /**
   * 인증된 사용자 본인의 기간별 집중 통계를 조회한다.
   *
   * @param userId Access Token으로 인증된 사용자 ID
   * @param period 필수 조회 단위. DAY, WEEK, MONTH 중 하나
   * @param date 기간에 포함되는 기준일. yyyy-MM-dd 형식, 미전달 시 한국 시간 기준 오늘
   * @param request 공통 응답의 요청 추적 ID를 제공할 HTTP 요청
   * @return 선택 기간·누적·평균 순공시간, 이전 기간 비교와 빈 구간을 포함한 그래프
   */
  @Operation(
      summary = "기간별 집중 통계 조회",
      description =
          """
          ### 요청 방법
          - `GET /api/v1/statistics/focus`, `Authorization: Bearer {accessToken}` 인증이 필요합니다.
          - 사용자 ID는 인증 정보에서 결정합니다. Path Parameter와 Request Body는 없습니다.
          - `period`는 필수이며 대문자 `DAY`, `WEEK`, `MONTH` 중 하나입니다.
          - `date`는 조회 기간에 포함되는 기준일이며, 정확히 `yyyy-MM-dd` 형식의 실제 존재하는 날짜여야 합니다.
          - 날짜를 생략하면 요청 시점의 `Asia/Seoul` 오늘을 사용합니다. 빈 값은 생략으로 처리하지 않습니다.
          - `period`·`date`의 빈 값, 공백, 중복 전달(같은 값 포함), 배열형 이름(`period[]`, `date[]`), 잘못된 대소문자·형식은 400입니다.
          - 조회 기간과 직전 기간을 한국 시간으로 정한 뒤, UTC 조회 경계가 저장 가능한 연도 1000~9999 범위에 포함되는지 검증합니다. 이 범위를 벗어나는 요청도 400입니다.

          ### 기간과 집계 대상
          - `DAY`는 기준일 00:00부터 다음 날 00:00 직전, `WEEK`는 기준일이 속한 월요일부터 일요일, `MONTH`는 해당 월의 1일부터 말일까지입니다.
          - `range.startDate`와 `range.endDate`는 모두 포함되는 한국 날짜입니다. UTC로 저장된 원본을 한국 날짜 경계로 집계합니다.
          - 본인의 `COMPLETED`·`STOPPED` 세션에서 종료 시각이 확정된 `FOCUS` 구간만 포함합니다. 진행 중인 세션, 미종료 구간, 휴식과 일시정지는 제외합니다.
          - 세션이 시작된 날짜와 무관하게 실제 집중 시간 중 선택 기간에 해당하는 부분만 집계합니다. 자정·시간·월 경계를 넘는 집중 구간도 각 구간에 나누어 포함합니다.
          - 원본 집중 구간마다 완성된 정수 초를 계산합니다. 1초 미만의 원본 구간은 0초이며, 여러 원본의 소수 초를 합쳐 추가하지 않습니다.
          - 구간을 나눌 때는 원본 시작부터 각 경계까지의 정수 초 차이를 사용해 원본 전체의 초가 경계에서 중복되거나 유실되지 않게 배분합니다.

          ### 요약과 비교
          - `summary.focusSeconds`는 선택 기간의 순공시간이며, 그래프의 모든 `focusSeconds` 합계와 같습니다.
          - `dailyAverageSeconds`는 `WEEK`에서 7, `MONTH`에서 해당 월의 전체 날짜 수로 나눈 정수 초입니다. 미기록 날짜와 아직 지나지 않은 날짜도 분모에 포함하며 소수점 이하는 버립니다.
          - `DAY`에는 `dailyAverageSeconds` 필드 자체가 없습니다. null이나 0으로 대신 반환하지 않습니다.
          - `previousFocusSeconds`는 직전 일·주·월 전체의 순공시간입니다. 월 비교는 각 달의 실제 날짜 수를 사용합니다.
          - `differenceSeconds`는 현재 합계에서 직전 합계를 뺀 값이며 음수일 수 있습니다.
          - `cumulativeFocusSeconds`는 선택 기간 종료 시점까지의 확정 순공시간으로, 선택 기간의 집중 시간도 포함합니다.
          - 선택 기간의 집계 결과가 0초이면 `200 OK`와 `hasRecords: false`입니다. 이전 기간이나 누적 합계는 과거 기록에 따라 0보다 클 수 있습니다.

          ### 그래프
          - `DAY`는 `HOUR` 단위 24개, `WEEK`는 `DAY` 단위 월~일 7개, `MONTH`는 `DAY` 단위 28~31개 구간을 시간·날짜 오름차순으로 반환합니다.
          - 미기록 구간도 생략하지 않고 0초로 반환합니다. 빈 통계에서도 구간 개수는 동일합니다.
          - 시간별 `key`는 한국 현지 시각과 오프셋을 포함한 ISO 8601 시각(예: `2026-10-13T09:00:00+09:00`), 날짜별 `key`는 `yyyy-MM-dd`입니다.
          - `label`은 일간 `00`~`23`, 주간 `월`~`일`, 월간 `1`~`31`의 일자 문자열입니다.
          - `isCurrent`는 조회 기준일이 아닌 실제 현재 한국 날짜 또는 시간 구간을 표시합니다. 현재가 포함되지 않는 과거·미래 기간은 모두 false입니다.
          - 과거 한국 표준시·서머타임 변경일에도 00~23 구간은 유지하며, 실제 시간대 경계를 반영합니다. 존재하지 않는 시간 구간은 0초, 반복된 시간은 같은 한국 시각 구간에 합산합니다.
          - 과거 시간대 전환으로 유효하지 않거나 반복되는 현지 시각의 `key`는 전환 전 오프셋을 사용한 구간 식별자입니다. 실제 집중 시간은 위 기간 경계로 계산합니다.

          ### 오류 응답
          - `400 INVALID_REQUEST`: `period` 누락·허용되지 않은 값, `date` 형식·유효성 오류, 빈 값·배열형·중복 파라미터 또는 지원하지 않는 조회 기간
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류

          서버 내부 쿼리나 예외 메시지는 응답에 포함하지 않습니다.
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "조회 성공. 기록이 없어도 0으로 채운 그래프와 hasRecords=false를 반환",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "일간 통계",
                      summary = "24개 시간 구간, 평균 필드 생략 및 이전 일 대비 감소",
                      value =
                          """
                            {
                              "success": true,
                              "data": {
                                "period": "DAY",
                                "range": {
                                  "startDate": "2026-10-13",
                                  "endDate": "2026-10-13"
                                },
                                "hasRecords": true,
                                "summary": {
                                  "focusSeconds": 5400,
                                  "cumulativeFocusSeconds": 360000
                                },
                                "comparison": {
                                  "previousFocusSeconds": 7200,
                                  "differenceSeconds": -1800
                                },
                                "chart": {
                                  "granularity": "HOUR",
                                  "points": [
                                    { "key": "2026-10-13T00:00:00+09:00", "label": "00", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T01:00:00+09:00", "label": "01", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T02:00:00+09:00", "label": "02", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T03:00:00+09:00", "label": "03", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T04:00:00+09:00", "label": "04", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T05:00:00+09:00", "label": "05", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T06:00:00+09:00", "label": "06", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T07:00:00+09:00", "label": "07", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T08:00:00+09:00", "label": "08", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T09:00:00+09:00", "label": "09", "focusSeconds": 1800, "isCurrent": false },
                                    { "key": "2026-10-13T10:00:00+09:00", "label": "10", "focusSeconds": 3600, "isCurrent": false },
                                    { "key": "2026-10-13T11:00:00+09:00", "label": "11", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T12:00:00+09:00", "label": "12", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T13:00:00+09:00", "label": "13", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T14:00:00+09:00", "label": "14", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T15:00:00+09:00", "label": "15", "focusSeconds": 0, "isCurrent": true },
                                    { "key": "2026-10-13T16:00:00+09:00", "label": "16", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T17:00:00+09:00", "label": "17", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T18:00:00+09:00", "label": "18", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T19:00:00+09:00", "label": "19", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T20:00:00+09:00", "label": "20", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T21:00:00+09:00", "label": "21", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T22:00:00+09:00", "label": "22", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-13T23:00:00+09:00", "label": "23", "focusSeconds": 0, "isCurrent": false }
                                  ]
                                }
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """),
                  @ExampleObject(
                      name = "주간 통계",
                      summary = "월~일 7개 구간, 전체 7일을 분모로 계산한 평균",
                      value =
                          """
                            {
                              "success": true,
                              "data": {
                                "period": "WEEK",
                                "range": {
                                  "startDate": "2026-10-12",
                                  "endDate": "2026-10-18"
                                },
                                "hasRecords": true,
                                "summary": {
                                  "focusSeconds": 12600,
                                  "dailyAverageSeconds": 1800,
                                  "cumulativeFocusSeconds": 360000
                                },
                                "comparison": {
                                  "previousFocusSeconds": 9000,
                                  "differenceSeconds": 3600
                                },
                                "chart": {
                                  "granularity": "DAY",
                                  "points": [
                                    { "key": "2026-10-12", "label": "월", "focusSeconds": 7200, "isCurrent": false },
                                    { "key": "2026-10-13", "label": "화", "focusSeconds": 5400, "isCurrent": true },
                                    { "key": "2026-10-14", "label": "수", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-15", "label": "목", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-16", "label": "금", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-17", "label": "토", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-18", "label": "일", "focusSeconds": 0, "isCurrent": false }
                                  ]
                                }
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """),
                  @ExampleObject(
                      name = "윤년 월간 통계",
                      summary = "2월 29개 구간, 정수 나눗셈으로 계산한 월 평균",
                      value =
                          """
                            {
                              "success": true,
                              "data": {
                                "period": "MONTH",
                                "range": {
                                  "startDate": "2024-02-01",
                                  "endDate": "2024-02-29"
                                },
                                "hasRecords": true,
                                "summary": {
                                  "focusSeconds": 90000,
                                  "dailyAverageSeconds": 3103,
                                  "cumulativeFocusSeconds": 90000
                                },
                                "comparison": {
                                  "previousFocusSeconds": 0,
                                  "differenceSeconds": 90000
                                },
                                "chart": {
                                  "granularity": "DAY",
                                  "points": [
                                    { "key": "2024-02-01", "label": "1", "focusSeconds": 86400, "isCurrent": false },
                                    { "key": "2024-02-02", "label": "2", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-03", "label": "3", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-04", "label": "4", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-05", "label": "5", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-06", "label": "6", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-07", "label": "7", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-08", "label": "8", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-09", "label": "9", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-10", "label": "10", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-11", "label": "11", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-12", "label": "12", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-13", "label": "13", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-14", "label": "14", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-15", "label": "15", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-16", "label": "16", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-17", "label": "17", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-18", "label": "18", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-19", "label": "19", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-20", "label": "20", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-21", "label": "21", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-22", "label": "22", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-23", "label": "23", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-24", "label": "24", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-25", "label": "25", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-26", "label": "26", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-27", "label": "27", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-28", "label": "28", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2024-02-29", "label": "29", "focusSeconds": 3600, "isCurrent": false }
                                  ]
                                }
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """),
                  @ExampleObject(
                      name = "선택 기간 미기록",
                      summary = "현재 합계는 0이지만 이전 기간과 누적 기록이 존재",
                      value =
                          """
                            {
                              "success": true,
                              "data": {
                                "period": "WEEK",
                                "range": {
                                  "startDate": "2026-10-19",
                                  "endDate": "2026-10-25"
                                },
                                "hasRecords": false,
                                "summary": {
                                  "focusSeconds": 0,
                                  "dailyAverageSeconds": 0,
                                  "cumulativeFocusSeconds": 360000
                                },
                                "comparison": {
                                  "previousFocusSeconds": 12600,
                                  "differenceSeconds": -12600
                                },
                                "chart": {
                                  "granularity": "DAY",
                                  "points": [
                                    { "key": "2026-10-19", "label": "월", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-20", "label": "화", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-21", "label": "수", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-22", "label": "목", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-23", "label": "금", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-24", "label": "토", "focusSeconds": 0, "isCurrent": false },
                                    { "key": "2026-10-25", "label": "일", "focusSeconds": 0, "isCurrent": false }
                                  ]
                                }
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "요청 파라미터가 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_REQUEST",
                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "example-request-id",
                                "timestamp": "2026-10-13T06:10:00Z"
                              }
                            }
                            """)))
  })
  CommonResponse<FocusStatisticsResponse> getFocusStatistics(
      @Parameter(hidden = true) String userId,
      @Parameter(
              description = "필수 조회 단위. 대문자 DAY·WEEK·MONTH만 허용하며 빈 값·배열형·중복 값은 거부",
              required = true,
              example = "WEEK",
              schema = @Schema(allowableValues = {"DAY", "WEEK", "MONTH"}))
          String period,
      @Parameter(
              description =
                  "조회 기간에 포함되는 기준일. 미전달 시 Asia/Seoul 오늘. yyyy-MM-dd의 실제 존재하는 날짜이며, 이전·현재 기간의 UTC 경계가 저장 가능한 연도 범위여야 함",
              example = "2026-10-13",
              schema =
                  @Schema(
                      type = "string",
                      format = "date",
                      pattern = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$",
                      minLength = 10,
                      maxLength = 10))
          String date,
      @Parameter(hidden = true) HttpServletRequest request);
}
