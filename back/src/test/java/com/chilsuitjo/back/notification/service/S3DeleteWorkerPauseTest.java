package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

/** 긴급 멈춤(#618): prod는 켜진 채로만 시작하므로 끄는 대신 멈춘다. 멈추면 줄을 가져가지 않고 드러난다. */
@ExtendWith(OutputCaptureExtension.class)
class S3DeleteWorkerPauseTest {

  @Test
  void 멈추면_작업자를_부르지_않고_풀면_부른다() {
    S3DeleteWorker worker = mock(S3DeleteWorker.class);
    S3DeletePoller poller = new S3DeletePoller(worker);

    ReflectionTestUtils.setField(poller, "paused", true);
    poller.poll();
    verify(worker, never()).runOnce();

    ReflectionTestUtils.setField(poller, "paused", false);
    poller.poll();
    verify(worker).runOnce();
  }

  @Test
  void 켜져_있어도_멈추면_지표가_1이고_error_로그가_남는다(CapturedOutput output) {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    new S3DeleteWorkerOffWarning(store(), meters, "true", true).warn();

    assertThat(meters.get("homestamp.photo.erase.worker.off").gauge().value()).isEqualTo(1);
    assertThat(output.getAll()).contains("사진 파일 삭제 작업자가 멈춰 있음");
  }

  @Test
  void 켜져_있고_멈추지_않으면_지표가_0이다() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    new S3DeleteWorkerOffWarning(store(), meters, "true", false).warn();

    assertThat(meters.get("homestamp.photo.erase.worker.off").gauge().value()).isZero();
  }

  @SuppressWarnings("unchecked")
  private static ObjectProvider<ErasedPhotoFiles> store() {
    ObjectProvider<ErasedPhotoFiles> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn((o, t) -> {});
    return provider;
  }
}
