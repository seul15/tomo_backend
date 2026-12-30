package com.tomo.user.service;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.integration.storage.ProfileImageClient.Asset;
import com.tomo.integration.storage.ProfileImageClient.AssetPage;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

@ExtendWith(MockitoExtension.class)
class ProfileImageCleanupSchedulerTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-29T00:00:00Z"), ZoneOffset.UTC);

  @Mock private ProfileImageClient client;
  @Mock private UserRepository userRepository;
  @Mock private RedissonClient redissonClient;
  @Mock private RLock lock;

  @Test
  @DisplayName("24시간 지난 미연결 이미지만 삭제하고 참조 중인 이미지는 유지한다")
  void deletesOnlyExpiredUnreferencedImages() throws Exception {
    // given
    when(redissonClient.getLock("tomo:profile-image:cleanup")).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);

    when(client.list(null))
        .thenReturn(
            new AssetPage(
                List.of(
                    expired("old"),
                    expired("referenced"),
                    new Asset("tomo/profiles/recent", Instant.parse("2026-11-29T00:00:00Z"), null)),
                null));

    when(userRepository.existsByProfileImagePublicIdAndAccountStatusNot(
            anyString(), eq(AccountStatus.DELETE)))
        .thenAnswer(invocation -> "tomo/profiles/referenced".equals(invocation.getArgument(0)));

    ProfileImageCleanupScheduler scheduler =
        new ProfileImageCleanupScheduler(client, userRepository, redissonClient, CLOCK);

    // when
    scheduler.cleanUnreferencedImages();

    // then
    verify(client).deleteListed(expired("old"));
    verify(client, never()).deleteListed(expired("referenced"));
    verify(client, never())
        .deleteListed(
            new Asset("tomo/profiles/recent", Instant.parse("2026-11-29T00:00:00Z"), null));
    verify(lock).unlock();
  }

  @Test
  @DisplayName("다른 인스턴스가 정리 작업을 실행 중이면 삭제를 시작하지 않는다")
  void skipsCleanupWhenLockUnavailable() throws Exception {
    // given
    when(redissonClient.getLock("tomo:profile-image:cleanup")).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(false);

    ProfileImageCleanupScheduler scheduler =
        new ProfileImageCleanupScheduler(client, userRepository, redissonClient, CLOCK);

    // when
    scheduler.cleanUnreferencedImages();

    // then
    verifyNoInteractions(client, userRepository);
    verify(lock, never()).unlock();
  }

  @Test
  @DisplayName("이미지 목록이 여러 페이지이면 마지막 페이지까지 정리한다")
  void deletesAssetsAcrossPages() throws Exception {
    // given
    when(redissonClient.getLock("tomo:profile-image:cleanup")).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);

    when(client.list(null)).thenReturn(new AssetPage(List.of(expired("first")), "next-page"));

    when(client.list("next-page")).thenReturn(new AssetPage(List.of(expired("second")), null));

    ProfileImageCleanupScheduler scheduler =
        new ProfileImageCleanupScheduler(client, userRepository, redissonClient, CLOCK);

    // when
    scheduler.cleanUnreferencedImages();

    // then
    verify(client).list(null);
    verify(client).list("next-page");
    verify(client).deleteListed(expired("first"));
    verify(client).deleteListed(expired("second"));
    verify(lock).unlock();
  }

  @Test
  @DisplayName("개별 이미지 삭제가 실패해도 다음 이미지 정리를 계속한다")
  void continuesWhenAssetDeletionFails() throws Exception {
    // given
    when(redissonClient.getLock("tomo:profile-image:cleanup")).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);

    when(client.list(null))
        .thenReturn(new AssetPage(List.of(expired("failed"), expired("next")), null));

    doThrow(new java.io.IOException("삭제 실패")).when(client).deleteListed(expired("failed"));

    ProfileImageCleanupScheduler scheduler =
        new ProfileImageCleanupScheduler(client, userRepository, redissonClient, CLOCK);

    // when
    scheduler.cleanUnreferencedImages();

    // then
    verify(client).deleteListed(expired("failed"));
    verify(client).deleteListed(expired("next"));
    verify(lock).unlock();
  }

  private static Asset expired(String name) {
    return new Asset("tomo/profiles/" + name, Instant.parse("2026-11-27T00:00:00Z"), null);
  }
}
