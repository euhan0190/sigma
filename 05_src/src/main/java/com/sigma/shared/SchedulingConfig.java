package com.sigma.shared;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 정기 작업(발송 큐 처리 등) 사용. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfig {}
