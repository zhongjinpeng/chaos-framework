package com.chaos.autoconfigure.ai;

import com.chaos.ai.tool.AnnotatedTools;
import com.chaos.ai.tool.ToolCallback;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.util.ClassUtils;

/**
 * 从容器中收集 {@code @AiTool} 方法：按 Bean 类型（CGLIB 代理取原始类）判断，调用经代理对象，切面照常生效。
 *
 * @author Michael
 * @since 4.1.0
 */
final class AiToolBeans {

    private AiToolBeans() {
    }

    static List<ToolCallback> collect(ConfigurableListableBeanFactory beanFactory) {
        List<ToolCallback> tools = new ArrayList<>();
        for (String name : beanFactory.getBeanDefinitionNames()) {
            BeanDefinition definition = beanFactory.getBeanDefinition(name);
            if (definition.isAbstract() || definition.getRole() == BeanDefinition.ROLE_INFRASTRUCTURE) {
                continue;
            }
            Class<?> type = beanFactory.getType(name, false);
            if (type == null) {
                continue;
            }
            Class<?> userType = ClassUtils.getUserClass(type);
            if (Proxy.isProxyClass(userType)) {
                Object bean = beanFactory.getBean(name);
                Class<?> target = AopProxyUtils.ultimateTargetClass(bean);
                if (AnnotatedTools.hasTools(target)) {
                    tools.addAll(AnnotatedTools.from(bean, target));
                }
            } else if (AnnotatedTools.hasTools(userType)) {
                Object bean = beanFactory.getBean(name);
                tools.addAll(AnnotatedTools.from(bean, ClassUtils.getUserClass(AopProxyUtils.ultimateTargetClass(bean))));
            }
        }
        return tools;
    }
}
