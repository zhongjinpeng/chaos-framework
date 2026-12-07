package com.chaos.security.aop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.security.annotation.Permission;
import com.chaos.security.permission.PermissionAspect;
import com.chaos.security.permission.PermissionDeniedException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanNameAware;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.Ordered;

/**
 * {@link SecurityAnnotationAdvisor} 切点与继承方法、Spring 生命周期排除逻辑单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SecurityAnnotationAdvisorTest {

    @Test
    void shouldInterceptInheritedBusinessMethodsWhileSkippingSpringLifecycleMethods() throws Exception {
        SecurityAnnotationAdvisor advisor = new SecurityAnnotationAdvisor(
                Permission.class,
                () -> new PermissionAspect((user, code) -> false),
                Ordered.LOWEST_PRECEDENCE - 100);

        SecuredOrderService target = new SecuredOrderService();
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvisor(advisor);
        SecuredOrderService proxy = (SecuredOrderService) factory.getProxy();

        // 未标注安全注解的普通 Bean 不应命中切点或被无差别代理
        assertThat(AopUtils.canApply(advisor, BaseService.class)).isFalse();

        // 容器生命周期方法、Aware 注入方法与 Object 基础方法不得触发无登录态权限异常
        proxy.setBeanName("securedOrderService");
        proxy.afterPropertiesSet();
        assertThat(target.initialized.get()).isTrue();
        assertThat(proxy.toString()).isNotBlank();

        // 继承自未加注解父类的业务方法与当前类自身的业务方法均必须被类级 @Permission 拦截保护
        assertThatThrownBy(proxy::inheritedAction)
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(proxy::ownAction)
                .isInstanceOf(PermissionDeniedException.class);
    }

    static class BaseService {
        public String inheritedAction() {
            return "inherited";
        }
    }

    @Permission("order:manage")
    static class SecuredOrderService extends BaseService implements InitializingBean, BeanNameAware {

        final AtomicBoolean initialized = new AtomicBoolean(false);

        @Override
        public void setBeanName(String name) {
            // Aware 注入回调不应被安全切面拦截
        }

        @Override
        public void afterPropertiesSet() {
            initialized.set(true);
        }

        public String ownAction() {
            return "own";
        }
    }
}
