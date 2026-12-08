package com.chaos.security.access;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.auth.LoginUser;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.AccessException;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.MethodExecutor;
import org.springframework.expression.MethodResolver;
import org.springframework.expression.PropertyAccessor;
import org.springframework.expression.TypedValue;
import org.springframework.expression.TypeLocator;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.ReflectiveMethodResolver;
import org.springframework.expression.spel.support.ReflectivePropertyAccessor;

/**
 * {@code @RequireAccess} 上的安全受限 SpEL 表达式求值器。
 *
 * <p>表达式可以引用方法参数（{@code #order}、{@code #p0}）、当前登录用户（{@code #user}）与目标 Bean
 * （{@code #root.target}）。为彻底阻断 SpEL 远程代码执行（RCE）风险，求值上下文显式禁用：</p>
 * <ul>
 *     <li>静态类型引用 {@code T(...)}；</li>
 *     <li>对象构造器调用 {@code new ...}；</li>
 *     <li>Spring 容器任意 Bean 引用 {@code @beanName}；</li>
 *     <li>对 {@link Class}、{@link ClassLoader}、{@link Runtime}、{@link ProcessBuilder}、{@link System} 等危险系统类的反射调用。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AccessExpressionEvaluator {

    private static final int EXPRESSION_CACHE_LIMIT = 1024;

    private static final TypeLocator DISABLED_TYPE_LOCATOR = typeName -> {
        throw new EvaluationException("Type reference T(" + typeName + ") is forbidden in @RequireAccess SpEL");
    };

    private static final MethodResolver SAFE_METHOD_RESOLVER = new ReflectiveMethodResolver() {
        @Override
        public MethodExecutor resolve(
                EvaluationContext context,
                Object targetObject,
                String name,
                List<org.springframework.core.convert.TypeDescriptor> argumentTypes) throws AccessException {
            if ("getClass".equals(name) || isForbiddenTargetType(targetObject == null ? null : targetObject.getClass())) {
                throw new AccessException("Forbidden reflective method invocation in @RequireAccess SpEL: " + name);
            }
            return super.resolve(context, targetObject, name, argumentTypes);
        }
    };

    private static final PropertyAccessor SAFE_PROPERTY_ACCESSOR = new ReflectivePropertyAccessor(false) {
        @Override
        public boolean canRead(EvaluationContext context, Object target, String name) throws AccessException {
            if ("class".equals(name) || isForbiddenTargetType(target == null ? null : target.getClass())) {
                throw new AccessException("Forbidden reflective property access in @RequireAccess SpEL: " + name);
            }
            return super.canRead(context, target, name);
        }

        @Override
        public TypedValue read(EvaluationContext context, Object target, String name) throws AccessException {
            if ("class".equals(name) || isForbiddenTargetType(target == null ? null : target.getClass())) {
                throw new AccessException("Forbidden reflective property access in @RequireAccess SpEL: " + name);
            }
            return super.read(context, target, name);
        }
    };

    private final ExpressionParser parser = new SpelExpressionParser();

    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    private final Map<String, Expression> expressions = new ConcurrentHashMap<>();

    /**
     * 求值并转换为字符串，表达式为空时返回空字符串。
     */
    public String evaluateAsString(String expression, Method method, Object[] args, Object target, LoginUser user) {
        Object value = evaluate(expression, method, args, target, user);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 求值表达式，表达式为空时返回 {@code null}。
     *
     * @throws ChaosDiagnosticException 表达式非法、触碰安全沙箱限制或求值失败时抛出
     */
    public Object evaluate(String expression, Method method, Object[] args, Object target, LoginUser user) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        Expression parsed = parse(expression, method);
        try {
            return parsed.getValue(context(method, args, target, user));
        } catch (RuntimeException ex) {
            throw fail(expression, method, "表达式求值失败：" + ex.getMessage(), ex);
        }
    }

    private Expression parse(String expression, Method method) {
        Expression cached = expressions.get(expression);
        if (cached != null) {
            return cached;
        }
        try {
            Expression parsed = parser.parseExpression(expression);
            if (expressions.size() >= EXPRESSION_CACHE_LIMIT) {
                expressions.clear();
            }
            expressions.putIfAbsent(expression, parsed);
            return parsed;
        } catch (RuntimeException ex) {
            throw fail(expression, method, "表达式无法解析：" + ex.getMessage(), ex);
        }
    }

    private final java.util.concurrent.ConcurrentMap<Method, String[]> parameterNamesCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final ParameterNameDiscoverer cachingParameterNameDiscoverer = new ParameterNameDiscoverer() {
        @Override
        public String[] getParameterNames(Method method) {
            String[] cached = parameterNamesCache.get(method);
            if (cached != null) {
                return cached.length == 0 ? null : cached;
            }
            String[] discovered = parameterNameDiscoverer.getParameterNames(method);
            String[] stored = discovered == null ? new String[0] : discovered;
            if (parameterNamesCache.size() < EXPRESSION_CACHE_LIMIT) {
                parameterNamesCache.putIfAbsent(method, stored);
            }
            return discovered;
        }

        @Override
        public String[] getParameterNames(java.lang.reflect.Constructor<?> ctor) {
            return parameterNameDiscoverer.getParameterNames(ctor);
        }
    };

    private EvaluationContext context(Method method, Object[] args, Object target, LoginUser user) {
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(
                target,
                method,
                args == null ? new Object[0] : args,
                cachingParameterNameDiscoverer);
        context.setTypeLocator(DISABLED_TYPE_LOCATOR);
        context.setConstructorResolvers(List.of());
        context.setBeanResolver(null);
        context.setMethodResolvers(List.of(SAFE_METHOD_RESOLVER));
        context.setPropertyAccessors(List.of(SAFE_PROPERTY_ACCESSOR));
        context.setVariable("user", user);
        return context;
    }

    private static boolean isForbiddenTargetType(Class<?> targetType) {
        if (targetType == null) {
            return false;
        }
        String pkg = targetType.getPackageName();
        return targetType == Class.class
                || ClassLoader.class.isAssignableFrom(targetType)
                || Runtime.class.isAssignableFrom(targetType)
                || ProcessBuilder.class.isAssignableFrom(targetType)
                || targetType == System.class
                || Thread.class.isAssignableFrom(targetType)
                || pkg.startsWith("java.lang.reflect")
                || pkg.startsWith("java.lang.invoke")
                || pkg.startsWith("javax.naming")
                || pkg.startsWith("javax.script");
    }

    private ChaosDiagnosticException fail(String expression, Method method, String cause, RuntimeException ex) {
        String location = method == null
                ? "@RequireAccess"
                : method.getDeclaringClass().getName() + "#" + method.getName() + " 上的 @RequireAccess";
        return new ChaosDiagnosticException(new ChaosDiagnostic(
                location + " 的表达式无法求值：" + expression,
                List.of(cause),
                List.of(
                        "表达式可用的变量：方法参数（#参数名 或 #p0）、当前登录用户 #user、目标 Bean #root.target",
                        "出于安全防护，禁止使用 T(...) 静态类调用、new 构造器与 @bean 引用",
                        "资源 ID 使用字面量时需要加引号，例如 resourceId = \"'fixed-id'\""
                )), ex);
    }
}
