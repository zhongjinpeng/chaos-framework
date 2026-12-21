package com.chaos.test.architecture.fixture.bad.application.command;

import com.chaos.test.architecture.fixture.bad.application.service.BadHelper;

/**
 * 架构断言测试用违规命令对象（反向依赖 application.service）。
 */
public record BadLeakyCommand(String code) {

    public BadLeakyCommand {
        code = BadHelper.clean(code);
    }
}
