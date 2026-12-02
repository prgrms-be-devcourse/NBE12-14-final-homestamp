package com.chilsuitjo.back.global.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 예약 작업(아웃박스 작업자, 기다림 타이머, 켜질 때 따라잡기)을 켠다. 작업 자체는 각 패키지가 {@code @Scheduled}로 둔다(04 "켜질 때 + 일정 간격").
 *
 * <p>앱 문맥을 띄우는 일회성 운영 명령(사진 속 다른 사람의 요청, {@code PhotoThirdPartyCommand})만 {@code
 * app.scheduling.enabled=false}로 끈다. 값이 없으면 켠다.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {}
