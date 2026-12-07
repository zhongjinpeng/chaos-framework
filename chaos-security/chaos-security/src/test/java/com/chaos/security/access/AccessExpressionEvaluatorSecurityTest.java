package com.chaos.security.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.auth.LoginUser;
import java.lang.reflect.Method;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link AccessExpressionEvaluator} SpEL 正常参数绑定与 RCE 沙箱阻断单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class AccessExpressionEvaluatorSecurityTest {

    @Test
    void shouldAllowParameterAndUserReadsWhileBlockingSpelRceVectors() throws Exception {
        AccessExpressionEvaluator evaluator = new AccessExpressionEvaluator();
        Method method = SampleResourceService.class.getMethod("findOrder", String.class);
        SampleResourceService target = new SampleResourceService();
        LoginUser user = new LoginUser("u-1", "michael", "t-1", Set.of("admin"), Set.of("order:read"));

        assertThat(evaluator.evaluateAsString("#p0", method, new Object[]{"ORD-9"}, target, user))
                .isEqualTo("ORD-9");
        assertThat(evaluator.evaluateAsString("#user.tenantId()", method, new Object[]{"ORD-9"}, target, user))
                .isEqualTo("t-1");

        // 静态类型引用 T(...) RCE 向量必须被沙箱阻断
        assertThatThrownBy(() -> evaluator.evaluateAsString(
                "T(java.lang.Runtime).getRuntime().availableProcessors()",
                method, new Object[]{"ORD-9"}, target, user))
                .isInstanceOf(ChaosDiagnosticException.class);

        // 构造器调用 new ProcessBuilder(...) RCE 向量必须被沙箱阻断
        assertThatThrownBy(() -> evaluator.evaluateAsString(
                "new java.lang.ProcessBuilder('id').toString()",
                method, new Object[]{"ORD-9"}, target, user))
                .isInstanceOf(ChaosDiagnosticException.class);

        // 通过实例 getClass().forName(...) 绕过沙箱反射向量必须被阻断
        assertThatThrownBy(() -> evaluator.evaluateAsString(
                "#p0.getClass().forName('java.lang.Runtime')",
                method, new Object[]{"ORD-9"}, target, user))
                .isInstanceOf(ChaosDiagnosticException.class);
    }

    public static class SampleResourceService {
        public String findOrder(String orderNo) {
            return orderNo;
        }
    }
}
