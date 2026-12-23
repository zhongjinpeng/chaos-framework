package com.chaos.test.architecture.fixture.modular.config;

import com.chaos.test.architecture.fixture.modular.org.application.port.OrgScopeLookup;

/** 多业务包服务的根 config 可以实现业务包端口。 */
public class BridgedOrgScopeLookup implements OrgScopeLookup {

    @Override
    public boolean isVisible(Long orgId) {
        return orgId != null;
    }
}
