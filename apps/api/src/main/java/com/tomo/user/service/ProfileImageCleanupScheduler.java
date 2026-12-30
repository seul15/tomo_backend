package com.tomo.user.service;

import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.repository.UserRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 이미지 저장소에 남은 24시간 초과 미연결 이미지 파일을 주 1회 정리한다. */
@Component
@Profile("(dev | prod) & !local & !test")
public class ProfileImageCleanupScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(ProfileImageCleanupScheduler.class);
  private static final String LOCK_KEY = "tomo:profile-image:cleanup";
  private static final Duration UNREFERENCED_AGE = Duration.ofHours(24);

  private final ProfileImageClient client;
  private final UserRepository userRepository;
  private final RedissonClient redissonClient;
  private final Clock clock;

  /**
   * 미연결 이미지 정리에 필요한 저장소·락·시계를 주입받는다.
   *
   * @param client 이미지 저장소 목록·삭제 연동
   * @param userRepository 이미지 참조 여부를 확인할 회원 저장소
   * @param redissonClient 다중 서버 중복 실행 방지
   * @param clock 삭제 기준 서버 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 이미지 저장소 연동 Bean을 정리 작업에서 공유하며 외부에 참조를 반환하지 않는다.")
  public ProfileImageCleanupScheduler(
      ProfileImageClient client,
      UserRepository userRepository,
      RedissonClient redissonClient,
      Clock clock) {
    this.client = client;
    this.userRepository = userRepository;
    this.redissonClient = redissonClient;
    this.clock = clock;
  }

  /**
   * 매주 월요일 UTC 04:00에 미연결 이미지를 정리한다.
   *
   * <p>다른 인스턴스가 실행 중이면 건너뛰고, 작업 중에는 Redisson watchdog으로 락을 유지한다.
   */
  @Scheduled(cron = "0 0 4 * * MON", zone = "UTC")
  public void cleanUnreferencedImages() {
    RLock lock = redissonClient.getLock(LOCK_KEY);
    boolean acquired = false;
    try {
      acquired = lock.tryLock(0, TimeUnit.SECONDS);
      if (!acquired) {
        return;
      }
      int deletedCount = removeExpiredAssets(clock.instant().minus(UNREFERENCED_AGE));

      if (deletedCount > 0) {
        LOG.info("미연결 프로필 이미지 정리 완료. 삭제 처리 건수={}", deletedCount);
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      LOG.warn("프로필 이미지 정리 작업 락 대기가 중단되었습니다.");
    } catch (Exception exception) {
      LOG.error("프로필 이미지 정리 작업 실패. 다음 정기 실행에서 재시도. type={}", exception.getClass().getSimpleName());
    } finally {
      if (acquired && lock.isHeldByCurrentThread()) {
        lock.unlock();
      }
    }
  }

  private int removeExpiredAssets(Instant cutoff) throws IOException {
    String cursor = null;
    int deletedCount = 0;
    do {
      ProfileImageClient.AssetPage page = client.list(cursor);
      for (ProfileImageClient.Asset asset : page.assets()) {
        if (!asset.createdAt().isBefore(cutoff)) {
          continue;
        }
        // 삭제 직전에도 참조 여부를 다시 확인해 신규 연결 파일 삭제를 줄인다.
        if (userRepository.existsByProfileImagePublicIdAndAccountStatusNot(
            asset.publicId(), AccountStatus.DELETE)) {
          continue;
        }
        try {
          client.deleteListed(asset);
          deletedCount++;
        } catch (Exception exception) {
          LOG.warn(
              "미연결 프로필 이미지 삭제 실패. 다음 정기 실행에서 재시도. type={}", exception.getClass().getSimpleName());
        }
      }
      cursor = page.nextCursor();
    } while (cursor != null && !cursor.isBlank());

    return deletedCount;
  }
}
