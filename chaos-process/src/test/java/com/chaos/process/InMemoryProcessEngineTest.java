package com.chaos.process;

import com.chaos.process.support.InMemoryProcessStore;

/**
 * 内存存储上的流程引擎契约测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class InMemoryProcessEngineTest extends ProcessEngineContractTest {

    @Override
    protected ProcessStore newStore() {
        return new InMemoryProcessStore();
    }
}
