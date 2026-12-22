package com.chaos.authorization.external;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Hashtable;
import java.util.Map;
import java.util.Objects;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * LDAP / Active Directory：用服务账号查找用户，再以用户的 DN 与密码绑定验证。请求参数 {@code username}、{@code password}。
 *
 * @author Michael
 * @since 4.4.0
 */
public class LdapIdentityProvider implements ExternalIdentityProvider {

    private static final String USERNAME = "username";

    private static final String PASSWORD = "password";

    private final Options options;

    public LdapIdentityProvider(Options options) {
        this.options = Objects.requireNonNull(options, "options");
    }

    @Override
    public String name() {
        return options.name();
    }

    @Override
    public String tenant() {
        return options.tenant();
    }

    @Override
    public String loginName(Map<String, Object> parameters) {
        return VerificationCodeLoginSupport.required(parameters, USERNAME);
    }

    @Override
    public ExternalIdentity authenticate(Map<String, Object> parameters) {
        String username = VerificationCodeLoginSupport.required(parameters, USERNAME).trim();
        // 空密码在 LDAP 中是匿名绑定，会被服务器当作成功，required 已拒绝空白值
        String password = VerificationCodeLoginSupport.required(parameters, PASSWORD);
        SearchResult entry = find(username);
        try {
            connect(entry.getNameInNamespace(), password).close();
        } catch (javax.naming.AuthenticationException | javax.naming.NoPermissionException e) {
            throw new BadCredentialsException("LDAP bind rejected", e);
        } catch (NamingException e) {
            throw new AuthenticationServiceException("LDAP server is unavailable", e);
        }
        try {
            String subject = value(entry, options.subjectAttribute());
            if (subject.isEmpty()) {
                throw new AuthenticationServiceException("LDAP entry has no attribute " + options.subjectAttribute());
            }
            return new ExternalIdentity(options.name(), subject, username, value(entry, options.displayNameAttribute()),
                    value(entry, options.mobileAttribute()), value(entry, options.emailAttribute()));
        } catch (NamingException e) {
            throw new AuthenticationServiceException("cannot read LDAP attributes", e);
        }
    }

    private SearchResult find(String username) {
        SearchControls controls = new SearchControls();
        controls.setSearchScope(SearchControls.SUBTREE_SCOPE);
        controls.setCountLimit(2);
        controls.setTimeLimit((int) options.readTimeout().toMillis());
        controls.setReturningAttributes(new String[] {options.subjectAttribute(), options.displayNameAttribute(),
                options.mobileAttribute(), options.emailAttribute()});
        DirContext context = null;
        try {
            context = connect(options.bindDn(), options.bindPassword());
            // 用户名作为过滤条件的参数传入，由 JNDI 转义，不能拼接到表达式里
            NamingEnumeration<SearchResult> results =
                    context.search(options.baseDn(), options.userFilter(), new Object[] {username}, controls);
            try {
                if (!results.hasMore()) {
                    throw new BadCredentialsException("LDAP user not found");
                }
                SearchResult entry = results.next();
                if (results.hasMore()) {
                    throw new AuthenticationServiceException("LDAP user filter matches more than one entry");
                }
                return entry;
            } finally {
                results.close();
            }
        } catch (NamingException e) {
            throw new AuthenticationServiceException("LDAP search failed", e);
        } finally {
            if (context != null) {
                try {
                    context.close();
                } catch (NamingException e) {
                    System.getLogger(LdapIdentityProvider.class.getName())
                            .log(System.Logger.Level.DEBUG, "failed to close LDAP context", e);
                }
            }
        }
    }

    private DirContext connect(String principal, String credentials) throws NamingException {
        Hashtable<String, Object> environment = new Hashtable<>();
        environment.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        environment.put(Context.PROVIDER_URL, options.url().toString());
        environment.put(Context.REFERRAL, "ignore");
        environment.put("com.sun.jndi.ldap.connect.timeout", Long.toString(options.connectTimeout().toMillis()));
        environment.put("com.sun.jndi.ldap.read.timeout", Long.toString(options.readTimeout().toMillis()));
        environment.put("java.naming.ldap.attributes.binary", "objectGUID");
        if (principal != null && !principal.isBlank()) {
            environment.put(Context.SECURITY_AUTHENTICATION, "simple");
            environment.put(Context.SECURITY_PRINCIPAL, principal);
            environment.put(Context.SECURITY_CREDENTIALS, credentials == null ? "" : credentials);
        }
        return new InitialDirContext(environment);
    }

    private static String value(SearchResult entry, String name) throws NamingException {
        Attribute attribute = entry.getAttributes().get(name);
        Object value = attribute == null || attribute.size() == 0 ? null : attribute.get();
        if (value instanceof byte[] bytes) {
            return HexFormat.of().formatHex(bytes);
        }
        return value == null ? "" : value.toString();
    }

    /**
     * 连接参数。
     *
     * @param name                 身份源名称
     * @param tenant               所属租户，为空表示不限
     * @param url                  地址，生产环境应使用 {@code ldaps://}
     * @param bindDn               查找用户的服务账号，为空时匿名查找
     * @param bindPassword         服务账号密码
     * @param baseDn               查找范围
     * @param userFilter           查找条件，{@code {0}} 为用户名，例如 {@code (uid={0})}、{@code (sAMAccountName={0})}
     * @param subjectAttribute     稳定标识属性：OpenLDAP 为 {@code entryUUID}，AD 为 {@code objectGUID}
     * @param displayNameAttribute 显示名称属性
     * @param mobileAttribute      手机号属性
     * @param emailAttribute       邮箱属性
     * @param connectTimeout       连接超时
     * @param readTimeout          读取超时
     */
    public record Options(String name, String tenant, URI url, String bindDn, String bindPassword, String baseDn,
                          String userFilter, String subjectAttribute, String displayNameAttribute,
                          String mobileAttribute, String emailAttribute, Duration connectTimeout,
                          Duration readTimeout) {

        public Options {
            Objects.requireNonNull(name, "name");
            tenant = tenant == null ? "" : tenant.trim();
            if (url == null || !"ldap".equals(url.getScheme()) && !"ldaps".equals(url.getScheme())) {
                throw new IllegalArgumentException("LDAP url must start with ldap:// or ldaps://");
            }
            Objects.requireNonNull(baseDn, "baseDn");
            if (userFilter == null || !userFilter.contains("{0}")) {
                throw new IllegalArgumentException("LDAP userFilter must contain {0}");
            }
            Objects.requireNonNull(subjectAttribute, "subjectAttribute");
            Objects.requireNonNull(connectTimeout, "connectTimeout");
            Objects.requireNonNull(readTimeout, "readTimeout");
        }

        @Override
        public String toString() {
            return "Options[name=" + name + ", url=" + url + ", baseDn=" + baseDn + "]";
        }
    }
}
