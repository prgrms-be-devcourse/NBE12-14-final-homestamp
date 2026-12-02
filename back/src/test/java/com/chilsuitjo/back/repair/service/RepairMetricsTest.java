package com.chilsuitjo.back.repair.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/** 하자 등록 지표(#806, #808 리뷰): 켜질 때 0으로 있고, 지표가 실패해도 이미 커밋된 등록의 응답을 바꾸지 않는다. */
class RepairMetricsTest {

  @Test
  void 켜지면_하자_등록_카운터가_0으로_있고_등록마다_하나씩_오른다() {
    var meters = new SimpleMeterRegistry();
    var metrics = new RepairMetrics(meters);

    assertThat(meters.get(RepairMetrics.REGISTERED).counter().count()).isZero();
    metrics.registered();
    assertThat(meters.get(RepairMetrics.REGISTERED).counter().count()).isEqualTo(1);
  }

  @Test
  void 카운터가_실패해도_예외를_밖으로_내지_않는다() {
    Counter broken = mock(Counter.class);
    doThrow(new IllegalStateException("지표 실패")).when(broken).increment();
    var meters =
        new SimpleMeterRegistry() {
          @Override
          protected Counter newCounter(Meter.Id id) {
            when(broken.getId()).thenReturn(id);
            return broken;
          }
        };
    var metrics = new RepairMetrics(meters);

    assertThatCode(metrics::registered).doesNotThrowAnyException();
  }
}
