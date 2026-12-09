package com.tomo.focus.controller;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.response.CommonResponse;
import com.tomo.focus.controller.docs.FocusStatisticsApiDocs;
import com.tomo.focus.dto.response.FocusStatisticsResponse;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.model.FocusSessionPeriod;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 인증된 사용자의 기간별 집중 통계 조회 API. */
@RestController
@RequestMapping("/api/v1/statistics/focus")
public class FocusStatisticsController implements FocusStatisticsApiDocs {
  private static final Logger LOG = LoggerFactory.getLogger(FocusStatisticsController.class);
  private static final Pattern DATE_PATTERN = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

  private final FocusQueryService focusQueryService;

  /**
   * 기존 집중 조회 서비스를 주입받는다.
   *
   * @param focusQueryService 집중 기록과 통계 조회 서비스
   */
  public FocusStatisticsController(FocusQueryService focusQueryService) {
    this.focusQueryService = focusQueryService;
  }

  /**
   * 본인의 확정된 집중 기록을 일·주·월 단위로 조회한다.
   *
   * @param userId Access Token으로 인증된 사용자 ID
   * @param period 필수 조회 단위. DAY, WEEK, MONTH 중 하나
   * @param date 조회 기간에 포함되는 기준일 원문. 미전달 시 한국 시간 기준 오늘
   * @param request 요청 추적 ID와 파라미터의 중복 여부를 확인할 HTTP 요청
   * @return 기간 요약·직전 기간 비교·누적 순공시간·그래프를 포함한 공통 응답
   * @throws BusinessException 인증 정보가 없거나 필수 값 누락, 조회 단위·날짜 오류, 배열형·중복 파라미터 또는 지원하지 않는 날짜 범위인 경우
   */
  @Override
  @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<FocusStatisticsResponse> getFocusStatistics(
      @AuthenticationPrincipal String userId,
      @RequestParam(value = "period", required = false) String period,
      @RequestParam(value = "date", required = false) String date,
      HttpServletRequest request) {
    for (String name : new String[] {"period", "date"}) {
      String[] values = request.getParameterValues(name);
      // Spring MVC가 이름 뒤에 []가 붙은 파라미터도 바인딩할 수 있으므로 명시적으로 거부한다.
      if (request.getParameterValues(name + "[]") != null
          || (values != null && (values.length != 1 || values[0].isEmpty()))) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
    }

    FocusStatisticsResponse response =
        FocusStatisticsResponse.from(
            focusQueryService.getFocusStatistics(userId, parsePeriod(period), parseDate(date)));
    LOG.debug("기간별 집중 통계 조회 완료");
    return CommonResponse.success(response, request.getRequestId());
  }

  /**
   * 대소문자 보정이나 공백 제거 없이 명세의 기간 이름만 허용한다.
   *
   * @param value 필수 기간 파라미터 원문
   * @return 기존 집중 조회에서 사용하는 기간 enum
   * @throws BusinessException 기간이 누락되었거나 허용된 이름이 아닌 경우
   */
  private static FocusSessionPeriod parsePeriod(String value) {
    if (value == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    try {
      return FocusSessionPeriod.valueOf(value);
    } catch (IllegalArgumentException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 날짜의 생략 여부를 유지하고 고정 길이 ISO 날짜와 실제 달력상의 유효성을 검증한다.
   *
   * <p>이전 기간까지 계산한 UTC 조회 경계가 저장 가능한 범위인지는 서비스에서 검증한다.
   *
   * @param value 날짜 파라미터 원문. 미전달 시 null
   * @return 변환된 기준일. 미전달 시 null
   * @throws BusinessException 날짜 형식이 다르거나 존재하지 않는 날짜인 경우
   */
  private static LocalDate parseDate(String value) {
    if (value == null) {
      return null;
    }
    if (!DATE_PATTERN.matcher(value).matches()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }
}
