package com.tomo.integration.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.api.gax.paging.Page;
import com.google.auth.ServiceAccountSigner;
import com.google.auth.oauth2.ComputeEngineCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.http.HttpTransportOptions;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;
import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class GcsProfileImageClientTest {
  private static final String BUCKET = "tomo-test";
  private static final String DEFAULT = "tomo/defaults/default.png";
  private static final String KEY = "tomo/profiles/12345678-1234-1234-1234-123456789abc.png";
  private final Storage storage = mock(Storage.class);
  private final GcsProfileImageClient client =
      new GcsProfileImageClient(storage, BUCKET, DEFAULT, Duration.ofHours(1));

  @ParameterizedTest
  @CsvSource({"image/jpeg,jpg", "image/png,png", "image/webp,webp"})
  @DisplayName("검증된 타입을 사용해 새 객체를 생성하고 DB 저장용 URL은 남기지 않는다")
  void upload(String type, String extension) throws IOException {
    // given
    byte[] bytes = {1, 2, 3};
    ArgumentCaptor<BlobInfo> info = ArgumentCaptor.forClass(BlobInfo.class);
    // when
    ProfileImageClient.UploadedImage uploaded = client.upload(bytes, type);
    // then
    verify(storage).create(info.capture(), eq(bytes), eq(Storage.BlobTargetOption.doesNotExist()));
    assertThat(uploaded.url()).isNull();
    assertThat(uploaded.publicId()).matches("tomo/profiles/[a-f0-9-]{36}\\." + extension);
    assertThat(info.getValue().getName()).isEqualTo(uploaded.publicId());
    assertThat(info.getValue().getBucket()).isEqualTo(BUCKET);
    assertThat(info.getValue().getContentType()).isEqualTo(type);
    assertThat(info.getValue().getCacheControl()).contains("no-store");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        DEFAULT,
        "tomo/local/profiles/test.png",
        "tomo/profiles/../defaults/default.png",
        "tomo/profiles/",
        "other"
      })
  @DisplayName("사용자 이미지 외의 객체를 삭제하거나 사용자 키로 서명하지 않는다")
  void forbidsOtherKeys(String key) {
    // then
    assertThatThrownBy(() -> client.delete(key)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> client.signUrl(key)).isInstanceOf(IOException.class);
    verifyNoInteractions(storage);
  }

  @Test
  @DisplayName("이미 삭제된 객체는 다시 삭제해도 성공으로 처리한다")
  void missingObject() {
    // when
    client.delete(KEY);
    // then
    verify(storage).delete(BlobId.of(BUCKET, KEY));
  }

  @Test
  @DisplayName("정리 작업은 조회한 페이지의 사용자 이미지와 해당 세대만 삭제한다")
  void listThenDelete() {
    // given
    @SuppressWarnings("unchecked")
    Page<Blob> page = mock(Page.class);
    Blob blob = mock(Blob.class);
    Blob other = mock(Blob.class);
    OffsetDateTime created = OffsetDateTime.parse("2026-12-01T00:00:00Z");
    when(blob.getName()).thenReturn(KEY);
    when(blob.getGeneration()).thenReturn(17L);
    when(blob.getCreateTimeOffsetDateTime()).thenReturn(created);
    when(other.getName()).thenReturn(DEFAULT);
    when(page.getValues()).thenReturn(List.of(blob, other));
    when(page.getNextPageToken()).thenReturn("next");
    when(storage.list(
            BUCKET,
            Storage.BlobListOption.prefix("tomo/profiles/"),
            Storage.BlobListOption.pageSize(500),
            Storage.BlobListOption.pageToken("cursor")))
        .thenReturn(page);
    // when
    var result = client.list("cursor");
    client.deleteListed(result.assets().getFirst());
    // then
    assertThat(result.assets())
        .containsExactly(new ProfileImageClient.Asset(KEY, created.toInstant(), 17L));
    assertThat(result.nextCursor()).isEqualTo("next");
    verify(storage).delete(BlobId.of(BUCKET, KEY), Storage.BlobSourceOption.generationMatch(17L));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = KEY)
  @DisplayName("기본 이미지와 사용자 이미지의 실제 SDK V4 서명 요청에 감사 목적과 만료 시간을 포함한다")
  void signsDisplayRequest(String key) throws Exception {
    // given
    ServiceAccountCredentials signer = mock(ServiceAccountCredentials.class);
    when(signer.getAccount()).thenReturn("test@example.com");
    when(signer.sign(any(byte[].class))).thenReturn(new byte[] {1, 2, 3});
    try (Storage sdk =
        StorageOptions.newBuilder()
            .setProjectId("tomo-test")
            .setCredentials(signer)
            .build()
            .getService()) {
      var signed = new GcsProfileImageClient(sdk, BUCKET, DEFAULT, Duration.ofHours(1));
      // when
      String url = signed.signUrl(key);
      // then
      assertThat(url)
          .contains(
              key == null ? DEFAULT : key,
              "X-Goog-Algorithm=GOOG4-RSA-SHA256",
              "X-Goog-Expires=3600",
              "x-goog-custom-audit-purpose=profile-image-display",
              "X-Goog-Signature=");
      verify(signer).sign(any(byte[].class));
    }
  }

  @Test
  @DisplayName("서명 연동 실패를 이미지 조회 오류로 변환한다")
  void signingFailure() {
    // given
    when(storage.signUrl(
            any(BlobInfo.class),
            eq(3600L),
            eq(TimeUnit.SECONDS),
            any(Storage.SignUrlOption[].class)))
        .thenThrow(new ServiceAccountSigner.SigningException("test", new IOException()));
    // then
    assertThatThrownBy(() -> client.signUrl(KEY)).isInstanceOf(IOException.class);
  }

  @ParameterizedTest
  @ValueSource(longs = {-1, 0, 604801})
  @DisplayName("유효하지 않은 서명 시간을 거부한다")
  void invalidTime(long seconds) {
    // then
    assertThatThrownBy(
            () -> new GcsProfileImageClient(storage, BUCKET, DEFAULT, Duration.ofSeconds(seconds)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("운영 SDK는 VM 서비스 계정과 저장소 HTTP 연결 및 읽기 제한을 사용한다")
  void buildsVmClient() throws Exception {
    // given
    StorageOptions options = GcsProfileImageClient.vmOptions();

    // then
    assertThat(options.getCredentials()).isInstanceOf(ComputeEngineCredentials.class);
    HttpTransportOptions transport = (HttpTransportOptions) options.getTransportOptions();
    assertThat(transport.getConnectTimeout()).isEqualTo(3000);
    assertThat(transport.getReadTimeout()).isEqualTo(5000);
    try (var sdk = options.getService()) {
      assertThat(sdk.getOptions().getCredentials()).isInstanceOf(ComputeEngineCredentials.class);
    }
  }

  @Test
  @DisplayName("서명 API 오류와 예상하지 못한 프로그래밍 오류를 구분한다")
  void preservesProgrammingFailures() {
    // given
    when(storage.signUrl(
            any(BlobInfo.class),
            eq(3600L),
            eq(TimeUnit.SECONDS),
            any(Storage.SignUrlOption[].class)))
        .thenThrow(new StorageException(403, "test"))
        .thenThrow(new RuntimeException(new IOException("metadata")))
        .thenThrow(new IllegalStateException("bug"));

    // then
    assertThatThrownBy(() -> client.signUrl(KEY))
        .isInstanceOf(IOException.class)
        .hasCauseInstanceOf(StorageException.class);
    assertThatThrownBy(() -> client.signUrl(KEY))
        .isInstanceOf(IOException.class)
        .hasCauseInstanceOf(IOException.class);
    assertThatThrownBy(() -> client.signUrl(KEY)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @Timeout(5)
  @DisplayName("IAM 서명이 지연되면 요청 대기를 제한하고 작업에 취소를 전달한다")
  void timesOutSlowSigning() throws Exception {
    // given
    CountDownLatch cancelled = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var slow =
        new GcsProfileImageClient(
            storage, BUCKET, DEFAULT, Duration.ofHours(1), Duration.ofMillis(500));
    when(storage.signUrl(
            any(BlobInfo.class),
            eq(3600L),
            eq(TimeUnit.SECONDS),
            any(Storage.SignUrlOption[].class)))
        .thenAnswer(
            call -> {
              try {
                release.await();
              } catch (InterruptedException interrupted) {
                cancelled.countDown();
                Thread.currentThread().interrupt();
              }
              throw new IllegalStateException();
            });

    // then
    try {
      assertThatThrownBy(() -> slow.signUrl(KEY))
          .isInstanceOf(IOException.class)
          .hasCauseInstanceOf(TimeoutException.class);
      assertThat(cancelled.await(2, TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
  }

  @ParameterizedTest
  @CsvSource({
    "' ',tomo/defaults/default.png",
    "gs://abc,tomo/defaults/default.png",
    "tomo-test,tomo/profiles/default.png",
    "tomo-test,tomo/defaults/../default.png"
  })
  @DisplayName("잘못된 버킷과 기본 이미지 경로를 SDK 초기화 전에 거부한다")
  void validatesFactoryConfiguration(String bucket, String object) {
    // then
    assertThatThrownBy(() -> GcsProfileImageClient.create(bucket, object, Duration.ofHours(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @Timeout(10)
  @DisplayName("동시 서명 슬롯이 가득 차면 추가 호출을 대기열에 쌓지 않고 종료 후 다시 사용할 수 있다")
  void boundsConcurrentSigning() throws Exception {
    // given
    int limit = GcsProfileImageClient.MAX_SIGNING_TASKS;
    CountDownLatch started = new CountDownLatch(limit);
    CountDownLatch release = new CountDownLatch(1);
    var bounded =
        new GcsProfileImageClient(
            storage, BUCKET, DEFAULT, Duration.ofHours(1), Duration.ofSeconds(6));
    when(storage.signUrl(
            any(BlobInfo.class),
            eq(3600L),
            eq(TimeUnit.SECONDS),
            any(Storage.SignUrlOption[].class)))
        .thenAnswer(
            call -> {
              started.countDown();
              release.await();
              return java.net.URI.create("https://example.com/image").toURL();
            });
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<String>> results = new ArrayList<>();
      try {
        // when
        for (int i = 0; i < limit; i++) {
          results.add(pool.submit(() -> bounded.signUrl(KEY)));
        }

        // then
        assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> bounded.signUrl(KEY))
            .isInstanceOf(IOException.class)
            .hasCauseInstanceOf(RejectedExecutionException.class);
      } finally {
        release.countDown();
      }
      for (Future<String> result : results) {
        assertThat(result.get(3, TimeUnit.SECONDS)).isEqualTo("https://example.com/image");
      }
    }
    assertThat(bounded.signUrl(KEY)).isEqualTo("https://example.com/image");
  }
}
