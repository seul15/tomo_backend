package com.tomo.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import com.tomo.integration.storage.CloudinaryProfileImageClient;
import com.tomo.integration.storage.GcsProfileImageClient;
import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.ProfileImageCleanupScheduler;
import com.tomo.user.service.ProfileImageService;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.api.RedissonClient;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProfileImageConfigTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(
              context ->
                  context.getBeanFactory().setConversionService(new ApplicationConversionService()))
          .withUserConfiguration(
              ProfileImageConfig.class,
              ProfileImageTestConfig.class,
              ProfileImageService.class,
              ProfileImageCleanupScheduler.class)
          .withBean(UserRepository.class, () -> mock(UserRepository.class))
          .withBean(RedissonClient.class, () -> mock(RedissonClient.class))
          .withBean(Clock.class, Clock::systemUTC);

  @ParameterizedTest
  @ValueSource(strings = {"local", "dev"})
  @DisplayName("로컬과 개발은 GCP 인증 없이 Cloudinary를 사용하며 개발에서만 정리한다")
  void cloudinaryOnly(String profile) {
    // when
    runner
        .withPropertyValues(
            "spring.profiles.active=" + profile,
            "tomo.profile.cloudinary.folder="
                + ("local".equals(profile) ? "tomo/local/profiles" : "tomo/profiles"),
            "tomo.profile.cloudinary.cloud-name=test",
            "tomo.profile.cloudinary.api-key=key",
            "tomo.profile.cloudinary.api-secret=secret")
        .run(
            context -> {
              // then
              assertThat(context)
                  .hasSingleBean(ProfileImageClient.class)
                  .hasSingleBean(CloudinaryProfileImageClient.class)
                  .doesNotHaveBean(GcsProfileImageClient.class);
              assertThat(context.getBeansOfType(ProfileImageCleanupScheduler.class))
                  .hasSize("dev".equals(profile) ? 1 : 0);
            });
  }

  @Test
  @DisplayName("운영에서는 Cloudinary 설정 없이 GCS와 정리 스케줄러만 등록한다")
  void prod() {
    // given
    String object = "tomo/defaults/default.png";
    // when
    runner
        .withPropertyValues(
            "spring.profiles.active=prod",
            "tomo.profile.gcs.bucket-name=bucket",
            "tomo.profile.gcs.default-profile-object=" + object,
            "tomo.profile.gcs.signed-url-expiration=1h")
        .run(
            context -> {
              // then
              assertThat(context)
                  .hasSingleBean(ProfileImageClient.class)
                  .hasSingleBean(ProfileImageCleanupScheduler.class)
                  .doesNotHaveBean(CloudinaryProfileImageClient.class);
              assertThat(context.getBean(ProfileImageClient.class))
                  .isInstanceOf(GcsProfileImageClient.class)
                  .isSameAs(context.getBean(ProfileImageClient.Signer.class));
              assertThat(context.getBean(ProfileImageService.class).uploadOrDefault(null))
                  .isEqualTo(new ProfileImageService.StoredImage(null, null));
            });
  }

  @Test
  @DisplayName("테스트에서는 인증 설정 없이 모의 저장소만 등록한다")
  void testProfile() {
    // when
    runner
        .withPropertyValues("spring.profiles.active=test")
        .run(
            context -> {
              // then
              assertThat(context)
                  .hasSingleBean(ProfileImageClient.class)
                  .doesNotHaveBean(ProfileImageCleanupScheduler.class);
              assertThat(mockingDetails(context.getBean(ProfileImageClient.class)).isMock())
                  .isTrue();
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"local,dev", "prod,dev", "prod,test", "prod", "unknown"})
  @DisplayName("충돌하는 환경 또는 누락된 운영 설정에서는 저장소를 임의 선택하지 않는다")
  void invalidProfiles(String profiles) {
    // then
    runner
        .withPropertyValues("spring.profiles.active=" + profiles)
        .run(context -> assertThat(context).hasFailed());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        " ",
        "tomo/defaults",
        "tomo/local/profiles",
        "tomo/profiles/",
        "tomo/profiles/.."
      })
  @DisplayName("개발 환경의 정리 경로가 전용 폴더와 다르면 실행을 차단한다")
  void rejectsInvalidDevFolder(String folder) {
    // then
    runner
        .withPropertyValues(
            "spring.profiles.active=dev",
            "tomo.profile.cloudinary.cloud-name=test",
            "tomo.profile.cloudinary.api-key=key",
            "tomo.profile.cloudinary.api-secret=secret",
            "tomo.profile.cloudinary.folder=" + folder)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .hasRootCauseInstanceOf(IllegalArgumentException.class));
  }

  @Test
  @DisplayName("로컬 설정으로 개발 서버의 이미지 폴더를 지정할 수 없다")
  void rejectsDevFolderInLocal() {
    // then
    runner
        .withPropertyValues(
            "spring.profiles.active=local",
            "tomo.profile.cloudinary.cloud-name=test",
            "tomo.profile.cloudinary.api-key=key",
            "tomo.profile.cloudinary.api-secret=secret",
            "tomo.profile.cloudinary.folder=tomo/profiles")
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .hasRootCauseInstanceOf(IllegalArgumentException.class));
  }
}
