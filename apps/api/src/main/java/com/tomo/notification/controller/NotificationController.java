package com.tomo.notification.controller;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.response.CommonResponse;
import com.tomo.notification.controller.docs.NotificationApiDocs;
import com.tomo.notification.dto.response.NotificationListResponse;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.exception.NotificationErrorCode;
import com.tomo.notification.service.NotificationFacade;
import com.tomo.notification.service.NotificationService;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 본인의 알림 조회 및 읽음 처리 API. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController implements NotificationApiDocs {
  private final NotificationFacade notificationFacade;
  private final NotificationService notificationService;

  /**
   * 알림 서비스와 Facade를 주입받는다.
   *
   * @param notificationFacade 목록 조회 Facade
   * @param notificationService 읽음 처리 서비스
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 알림 서비스와 Facade를 공유 의존성으로 주입받는다.")
  public NotificationController(
      NotificationFacade notificationFacade, NotificationService notificationService) {
    this.notificationFacade = notificationFacade;
    this.notificationService = notificationService;
  }

  /**
   * 본인의 유효한 알림을 필터 및 페이지 조건으로 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param type 유형 필터
   * @param read 읽음 필터
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param request HTTP 요청
   * @return 알림 목록 응답
   * @throws BusinessException 필터 또는 페이지 형식 오류
   */
  @Override
  @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<NotificationListResponse> getNotifications(
      @AuthenticationPrincipal String userId,
      @RequestParam(value = "type", required = false) String type,
      @RequestParam(value = "read", required = false) String read,
      @RequestParam(value = "page", required = false) String page,
      @RequestParam(value = "size", required = false) String size,
      HttpServletRequest request) {
    for (String name : new String[] {"type", "read", "page", "size"}) {
      String[] values = request.getParameterValues(name);
      if (values != null && (values.length != 1 || values[0].isEmpty())) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
    }
    NotificationListResponse response =
        NotificationListResponse.from(
            notificationFacade.getNotifications(
                userId,
                parseType(type),
                parseRead(read).orElse(null),
                parsePageValue(page, NotificationService.DEFAULT_PAGE),
                parsePageValue(size, NotificationService.DEFAULT_SIZE)));
    return CommonResponse.success(response, request.getRequestId());
  }

  /**
   * 본인 알림을 읽음 처리한다. 이미 읽은 알림은 최초 읽음 시각을 유지한다.
   *
   * @param userId 인증된 사용자 ID
   * @param notificationId 알림 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   * @throws BusinessException 알림 ID, 회원 상태, 소유권 또는 만료 조건이 유효하지 않거나 DB 잠금 경합이 발생한 경우
   */
  @Override
  @PatchMapping(value = "/{notificationId}/read", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> markRead(
      @AuthenticationPrincipal String userId,
      @PathVariable("notificationId") String notificationId,
      HttpServletRequest request) {
    notificationService.markRead(userId, parseNotificationId(notificationId));
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  /**
   * 본인의 전체 유효 알림을 읽음 처리한다. 이미 읽은 알림의 읽음 시각은 유지한다.
   *
   * @param userId 인증된 사용자 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   * @throws BusinessException 회원 상태가 유효하지 않거나 DB 잠금 경합이 발생한 경우
   */
  @Override
  @PatchMapping(value = "/read-all", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> markAllRead(
      @AuthenticationPrincipal String userId, HttpServletRequest request) {
    notificationService.markAllRead(userId);
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  /**
   * API에서 사용하는 알림 유형 이름만 허용하고, 생략된 유형은 필터링하지 않는다.
   *
   * @param value 유형 필터 원문. 생략 시 null
   * @return 알림 유형. 생략 시 null
   * @throws BusinessException 지원하지 않는 알림 유형인 경우
   */
  private static NotificationType parseType(String value) {
    if (value == null) {
      return null;
    }
    return Arrays.stream(NotificationType.values())
        .filter(type -> type.getApiName().equals(value))
        .findFirst()
        .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_REQUEST));
  }

  /**
   * 읽음 필터의 생략 여부를 보존하고 문자열 true와 false만 허용한다.
   *
   * @param value 읽음 필터 원문. 생략 시 null
   * @return 읽음 여부. 생략 시 빈 Optional
   * @throws BusinessException 허용하지 않는 읽음 필터인 경우
   */
  private static Optional<Boolean> parseRead(String value) {
    if (value == null) {
      return Optional.empty();
    }
    return switch (value) {
      case "true" -> Optional.of(Boolean.TRUE);
      case "false" -> Optional.of(Boolean.FALSE);
      default -> throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    };
  }

  /**
   * 페이지 입력을 정수로 변환한다. 업무상 허용 범위는 서비스에서 검증한다.
   *
   * @param value 페이지 번호 또는 크기 원문
   * @param defaultValue 필터 생략 시 사용할 기본값
   * @return 변환한 정수 또는 기본값
   * @throws BusinessException 숫자 형식이 아니거나 int 범위를 초과한 경우
   */
  private static int parsePageValue(String value, int defaultValue) {
    if (value == null) {
      return defaultValue;
    }
    if (!value.matches("[0-9]+")) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 알림 ID의 숫자 형식과 long 범위를 검증한다. 양수 여부는 서비스에서 검증한다.
   *
   * @param value 알림 ID 원문
   * @return 변환된 알림 ID
   * @throws BusinessException ID가 누락되거나 숫자 형식 또는 long 범위를 위반한 경우
   */
  private static long parseNotificationId(String value) {
    if (value == null || !value.matches("[0-9]+")) {
      throw new BusinessException(NotificationErrorCode.INVALID_NOTIFICATION_ID);
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException exception) {
      throw new BusinessException(NotificationErrorCode.INVALID_NOTIFICATION_ID);
    }
  }
}
