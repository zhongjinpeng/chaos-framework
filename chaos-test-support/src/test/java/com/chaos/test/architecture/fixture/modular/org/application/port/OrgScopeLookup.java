package com.chaos.test.architecture.fixture.modular.org.application.port;

/** 由根 config 桥接实现的业务包端口。 */
public interface OrgScopeLookup {

    boolean isVisible(Long orgId);
}
