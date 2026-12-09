/** 모든 모듈이 사용하는 공통 기반: 테넌트 컨텍스트, DB 접근, 오류 처리, 암호화, 보안. */
@ApplicationModule(type = ApplicationModule.Type.OPEN)
package com.sigma.shared;

import org.springframework.modulith.ApplicationModule;
