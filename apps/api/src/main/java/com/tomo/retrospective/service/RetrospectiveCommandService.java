package com.tomo.retrospective.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.entity.FocusReflection;
import com.tomo.retrospective.entity.ReflectionDistraction;
import com.tomo.retrospective.exception.FocusRecordErrorCode;
import com.tomo.retrospective.repository.FocusReflectionRepository;
import com.tomo.retrospective.repository.ReflectionDistractionRepository;
import com.tomo.retrospective.service.command.CreateFocusReflectionCommand;
import com.tomo.retrospective.service.command.UpdateFocusReflectionCommand;
import com.tomo.retrospective.service.model.FocusReflectionCreateResult;
import com.tomo.retrospective.service.model.FocusReflectionUpdateTarget;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 집중 회고 작성·수정 및 회원 탈퇴에 따른 회고 삭제를 수행한다. */
@Service
public class RetrospectiveCommandService implements RetrospectiveWithdrawalService {
  private static final Logger LOG = LoggerFactory.getLogger(RetrospectiveCommandService.class);

  /** 최소 집중도 점수. */
  public static final int MIN_FOCUS_SCORE = 1;

  /** 최대 집중도 점수. */
  public static final int MAX_FOCUS_SCORE = 5;

  /** 기타 방해요소 및 한 줄 회고 최대 길이. */
  public static final int MAX_TEXT_LENGTH = 500;

  private static final long MIN_UPDATE_INCREMENT_NANOS = 1000L;

  private final FocusReflectionRepository focusReflectionRepository;
  private final ReflectionDistractionRepository reflectionDistractionRepository;
  private final Clock clock;

  /**
   * 집중 회고·방해요소 저장소와 UTC 기준 시계를 주입받는다.
   *
   * @param focusReflectionRepository 집중 회고 저장소
   * @param reflectionDistractionRepository 집중 회고 방해요소 저장소
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 저장소 빈을 공유 의존성으로 주입받는다.")
  public RetrospectiveCommandService(
      FocusReflectionRepository focusReflectionRepository,
      ReflectionDistractionRepository reflectionDistractionRepository,
      Clock clock) {
    this.focusReflectionRepository = focusReflectionRepository;
    this.reflectionDistractionRepository = reflectionDistractionRepository;
    this.clock = clock;
  }

  /**
   * 종료된 집중 세션에 집중 회고를 작성한다.
   *
   * @param command 집중 회고 작성 입력 값
   * @return 생성된 집중 회고 ID
   * @throws BusinessException 인증 정보가 없거나, 입력값이 유효하지 않거나, 이미 회고가 존재하는 경우
   */
  @Transactional
  public FocusReflectionCreateResult createReflection(CreateFocusReflectionCommand command) {
    validateCreateCommand(command);

    if (focusReflectionRepository.existsBySessionId(command.sessionId())) {
      LOG.debug("집중 회고 작성 거부. 이미 회고가 존재하는 세션");
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_ALREADY_EXISTS);
    }

    LocalDateTime createdAt =
        LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS);
    String normalizedOtherDistraction = normalizeOptionalText(command.otherDistraction());
    String normalizedNote = normalizeOptionalText(command.note());

    FocusReflection reflection =
        new FocusReflection(
            command.sessionId(),
            command.focusScore(),
            normalizedOtherDistraction,
            normalizedNote,
            createdAt);

    FocusReflection saved;
    try {
      saved = focusReflectionRepository.saveAndFlush(reflection);
    } catch (DataIntegrityViolationException exception) {
      LOG.debug("집중 회고 작성 동시 요청 충돌 발생");
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_ALREADY_EXISTS);
    }

    List<FocusDistractionCode> distractions = command.distractions();
    if (distractions != null && !distractions.isEmpty()) {
      List<ReflectionDistraction> entities =
          distractions.stream()
              .map(code -> new ReflectionDistraction(saved.getId(), code))
              .toList();
      reflectionDistractionRepository.saveAllAndFlush(entities);
    }

    return new FocusReflectionCreateResult(saved.getId());
  }

  /**
   * 수정 대상 집중 회고의 현재 상태를 조회한다.
   *
   * @param recordId 수정할 집중 회고 ID
   * @return 수정 대상 집중 회고 스냅샷
   * @throws BusinessException recordId가 유효하지 않거나 집중 회고가 존재하지 않는 경우
   */
  @Transactional(readOnly = true)
  public FocusReflectionUpdateTarget getReflectionForUpdate(Long recordId) {
    if (recordId == null || recordId <= 0L) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    FocusReflection existing =
        focusReflectionRepository
            .findById(recordId)
            .orElseThrow(() -> new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_NOT_FOUND));
    return new FocusReflectionUpdateTarget(
        existing.getId(),
        existing.getSessionId(),
        existing.getFocusScore(),
        existing.getOtherDistraction(),
        existing.getNote(),
        existing.getUpdatedAt());
  }

  /**
   * 기존 집중 회고에 요청된 필드만 부분 수정한다.
   *
   * @param command 집중 회고 수정 입력 값
   * @param existing 수정 대상 집중 회고 스냅샷
   * @throws BusinessException 입력값이 유효하지 않거나 동시 수정 충돌이 발생한 경우
   */
  @Transactional
  public void updateReflection(
      UpdateFocusReflectionCommand command, FocusReflectionUpdateTarget existing) {
    validateUpdateCommand(command);
    if (existing == null
        || !command.recordId().equals(existing.recordId())
        || existing.updatedAt() == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    Set<UpdateFocusReflectionCommand.Field> providedFields = command.providedFields();
    int nextFocusScore =
        providedFields.contains(UpdateFocusReflectionCommand.Field.FOCUS_SCORE)
            ? command.focusScore()
            : existing.focusScore();
    String nextOtherDistraction =
        providedFields.contains(UpdateFocusReflectionCommand.Field.OTHER_DISTRACTION)
            ? normalizeOptionalText(command.otherDistraction())
            : existing.otherDistraction();
    String nextNote =
        providedFields.contains(UpdateFocusReflectionCommand.Field.NOTE)
            ? normalizeOptionalText(command.note())
            : existing.note();
    LocalDateTime nextUpdatedAt = nextUpdatedAt(existing.updatedAt());

    int updatedCount;
    try {
      updatedCount =
          focusReflectionRepository.updateReflection(
              existing.recordId(),
              existing.updatedAt(),
              (byte) nextFocusScore,
              nextOtherDistraction,
              nextNote,
              nextUpdatedAt);
    } catch (DataIntegrityViolationException exception) {
      LOG.debug("집중 회고 수정 동시 요청 제약 조건 충돌 발생");
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_CONFLICT);
    }

    if (updatedCount != 1) {
      LOG.debug("집중 회고 수정 동시 요청 상태 충돌 발생");
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_CONFLICT);
    }

    if (providedFields.contains(UpdateFocusReflectionCommand.Field.DISTRACTIONS)) {
      try {
        reflectionDistractionRepository.deleteAllByFocusReflectionId(existing.recordId());
        List<FocusDistractionCode> distractions = command.distractions();
        if (distractions != null && !distractions.isEmpty()) {
          List<ReflectionDistraction> entities =
              distractions.stream()
                  .map(code -> new ReflectionDistraction(existing.recordId(), code))
                  .toList();
          reflectionDistractionRepository.saveAllAndFlush(entities);
        }
      } catch (DataIntegrityViolationException exception) {
        LOG.debug("집중 회고 방해요소 수정 동시 요청 충돌 발생");
        throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_CONFLICT);
      }
    }
  }

  /**
   * 집중 회고 작성 입력 값이 도메인 검증 조건을 충족하는지 확인한다.
   *
   * @param command 검증할 집중 회고 작성 Command
   * @throws BusinessException 인증 정보가 없거나, 필수·선택 필드가 도메인 조건을 위반한 경우
   */
  public static void validateCreateCommand(CreateFocusReflectionCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if (command.sessionId() == null || command.sessionId().isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.focusScore() == null
        || command.focusScore() < MIN_FOCUS_SCORE
        || command.focusScore() > MAX_FOCUS_SCORE) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    validateDistractions(command.distractions());
    validateOptionalTextLength(command.otherDistraction());
    validateOptionalTextLength(command.note());
  }

  /**
   * 집중 회고 수정 입력 값이 도메인 검증 조건을 충족하는지 확인한다.
   *
   * @param command 검증할 집중 회고 수정 Command
   * @throws BusinessException 인증 정보가 없거나, recordId 또는 요청된 필드가 도메인 조건을 위반한 경우
   */
  public static void validateUpdateCommand(UpdateFocusReflectionCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if (command.recordId() == null || command.recordId() <= 0L) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    Set<UpdateFocusReflectionCommand.Field> providedFields = command.providedFields();
    if (providedFields.isEmpty()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (providedFields.contains(UpdateFocusReflectionCommand.Field.FOCUS_SCORE)
        && (command.focusScore() == null
            || command.focusScore() < MIN_FOCUS_SCORE
            || command.focusScore() > MAX_FOCUS_SCORE)) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (providedFields.contains(UpdateFocusReflectionCommand.Field.DISTRACTIONS)) {
      validateDistractions(command.distractions());
    }
    if (providedFields.contains(UpdateFocusReflectionCommand.Field.OTHER_DISTRACTION)) {
      validateOptionalTextLength(command.otherDistraction());
    }
    if (providedFields.contains(UpdateFocusReflectionCommand.Field.NOTE)) {
      validateOptionalTextLength(command.note());
    }
  }

  private LocalDateTime nextUpdatedAt(LocalDateTime previousUpdatedAt) {
    LocalDateTime now =
        LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS);
    if (previousUpdatedAt != null && !now.isAfter(previousUpdatedAt)) {
      return previousUpdatedAt.plusNanos(MIN_UPDATE_INCREMENT_NANOS);
    }
    return now;
  }

  private static void validateDistractions(List<FocusDistractionCode> distractions) {
    if (distractions == null) {
      return;
    }
    Set<FocusDistractionCode> seen = EnumSet.noneOf(FocusDistractionCode.class);
    for (FocusDistractionCode code : distractions) {
      if (code == null || !seen.add(code)) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
    }
  }

  private static void validateOptionalTextLength(String text) {
    if (text != null && text.codePointCount(0, text.length()) > MAX_TEXT_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static String normalizeOptionalText(String text) {
    if (text == null) {
      return null;
    }
    String trimmed = text.strip();
    return trimmed.isEmpty() ? null : trimmed;
  }

  /**
   * 탈퇴 대상 집중 세션에 연결된 회고와 방해요소를 물리 삭제한다.
   *
   * <p>회원 탈퇴 트랜잭션에서 집중 세션 삭제 전에 수행한다. 외래 키 제약에 따라 회고에 연결된 방해요소를 먼저 삭제한 뒤 회고를 삭제한다. 삭제 대상 집중 세션이 없으면
   * 삭제 쿼리를 실행하지 않는다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteBySessionIds(List<String> sessionIds) {
    if (sessionIds.isEmpty()) {
      return;
    }

    reflectionDistractionRepository.deleteAllBySessionIds(sessionIds);
    focusReflectionRepository.deleteAllBySessionIds(sessionIds);
  }
}
