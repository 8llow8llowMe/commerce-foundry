package com.commercefoundry.domainlayer.aiusage.application.port.out;

import java.util.Optional;
import java.util.function.Supplier;

public interface AiUsageBudgetSavepointPort {

    /** 일 거절 때 예산 쓰기만 복구한다. 작업 키 선점은 호출자의 트랜잭션에 남긴다. */
    <T> Optional<T> attempt(Supplier<T> reserve);
}
