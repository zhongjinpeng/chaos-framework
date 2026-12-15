package com.chaos.audit.operation;

import org.aopalliance.aop.Advice;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.AbstractPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;

/**
 * 拦截 {@link OperationLog} 方法的 Advisor。顺序晚于事务切面：操作日志在事务提交或回滚之后才确定结果。
 *
 * @author Michael
 * @since 1.0.0
 */
public class OperationLogAdvisor extends AbstractPointcutAdvisor {

    private final transient OperationLogInterceptor interceptor;

    /**
     * 创建 Advisor。
     *
     * @param interceptor 拦截器
     */
    public OperationLogAdvisor(OperationLogInterceptor interceptor) {
        this.interceptor = interceptor;
        // 数值越小越外层：放在事务切面（默认最低优先级）之外，异常已经从事务中抛出后再记录结果。
        setOrder(Integer.MAX_VALUE - 1000);
    }

    @Override
    public Pointcut getPointcut() {
        return AnnotationMatchingPointcut.forMethodAnnotation(OperationLog.class);
    }

    @Override
    public Advice getAdvice() {
        return interceptor;
    }
}
