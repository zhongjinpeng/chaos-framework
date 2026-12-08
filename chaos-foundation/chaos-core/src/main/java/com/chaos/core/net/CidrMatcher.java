package com.chaos.core.net;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * IP / CIDR 白名单匹配器。
 *
 * <p>用于判断请求的直连对端是否为可信代理（网关、负载均衡）。只有来自可信代理的
 * {@code X-Forwarded-For} 和身份透传头才能被信任，否则任何客户端都能伪造 IP 绕过黑名单与限流，
 * 或伪造用户/租户身份。</p>
 *
 * <p>支持 IPv4、IPv6 单地址及 CIDR 表示法，例如 {@code 10.0.0.0/8}、{@code 192.168.1.10}、
 * {@code fd00::/8}。解析完全在内存中按 RFC 4291 字面量规则完成，绝不调用 DNS 解析，
 * 避免在 Netty 事件循环或 Servlet 线程上阻塞。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class CidrMatcher {

    private static final int MAX_IP_LITERAL_LENGTH = 45;

    private final List<Range> ranges;

    private CidrMatcher(List<Range> ranges) {
        this.ranges = List.copyOf(ranges);
    }

    /**
     * 根据 CIDR 列表创建匹配器。
     *
     * @param cidrs IP 或 CIDR 列表，空白项会被忽略
     * @return 匹配器
     * @throws IllegalArgumentException 存在无法解析的条目时抛出，保证配置错误在启动期暴露
     */
    public static CidrMatcher of(Collection<String> cidrs) {
        List<Range> ranges = new ArrayList<>();
        if (cidrs != null) {
            for (String cidr : cidrs) {
                if (cidr == null || cidr.isBlank()) {
                    continue;
                }
                ranges.add(Range.parse(cidr.trim()));
            }
        }
        return new CidrMatcher(ranges);
    }

    /**
     * 根据 CIDR 列表创建匹配器，跳过无法解析的条目。
     *
     * <p>用于运行期可动态刷新的配置（如 Nacos 下发的网关可信代理、黑名单）：单条错误配置不应让每个请求都抛异常。
     * 启动期能校验的配置应优先使用 {@link #of(Collection)}。</p>
     *
     * @param cidrs IP 或 CIDR 列表
     * @return 匹配器
     */
    public static CidrMatcher lenient(Collection<String> cidrs) {
        List<Range> ranges = new ArrayList<>();
        if (cidrs != null) {
            for (String cidr : cidrs) {
                if (cidr == null || cidr.isBlank()) {
                    continue;
                }
                try {
                    ranges.add(Range.parse(cidr.trim()));
                } catch (IllegalArgumentException ex) {
                    // 跳过非法条目，保留其余合法规则。
                }
            }
        }
        return new CidrMatcher(ranges);
    }

    /**
     * 创建不匹配任何地址的匹配器。
     */
    public static CidrMatcher none() {
        return new CidrMatcher(List.of());
    }

    /**
     * 是否未配置任何条目。
     */
    public boolean isEmpty() {
        return ranges.isEmpty();
    }

    /**
     * 判断地址是否命中任一条目。
     *
     * @param address 字面量 IP 地址；非法地址返回 {@code false}
     * @return 命中返回 {@code true}
     */
    public boolean matches(String address) {
        if (ranges.isEmpty()) {
            return false;
        }
        byte[] bytes = parseLiteral(address);
        if (bytes == null) {
            return false;
        }
        for (Range range : ranges) {
            if (range.contains(bytes)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断地址是否命中任一规则，忽略无法解析的规则。
     *
     * <p>用于黑名单等运行期可动态刷新的规则列表：单条错误配置不应让整个过滤器抛异常，
     * 与 {@link #of(Collection)} 的启动期严格校验区分开。</p>
     *
     * @param address 字面量 IP 地址
     * @param rules IP 或 CIDR 规则
     * @return 命中任一合法规则返回 {@code true}
     */
    public static boolean matchesAny(String address, Collection<String> rules) {
        return lenient(rules).matches(address);
    }

    /**
     * 判断字符串是否为合法的字面量 IP 地址。
     */
    public static boolean isIpLiteral(String address) {
        return parseLiteral(address) != null;
    }

    /**
     * 纯内存解析字面量 IPv4 / IPv6 地址，绝不触发 DNS 查询。
     */
    static byte[] parseLiteral(String address) {
        if (address == null) {
            return null;
        }
        String value = address.trim();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        int zoneIndex = value.indexOf('%');
        if (zoneIndex >= 0) {
            value = value.substring(0, zoneIndex);
        }
        if (value.isEmpty() || value.length() > MAX_IP_LITERAL_LENGTH) {
            return null;
        }
        if (value.indexOf(':') >= 0) {
            return parseIpv6(value);
        }
        return parseIpv4(value);
    }

    private static byte[] parseIpv4(String value) {
        byte[] result = new byte[4];
        int partIndex = 0;
        int start = 0;
        int length = value.length();
        for (int i = 0; i <= length; i++) {
            if (i == length || value.charAt(i) == '.') {
                int partLen = i - start;
                if (partIndex >= 4 || partLen < 1 || partLen > 3) {
                    return null;
                }
                int octet = 0;
                for (int j = start; j < i; j++) {
                    char ch = value.charAt(j);
                    if (ch < '0' || ch > '9') {
                        return null;
                    }
                    octet = octet * 10 + (ch - '0');
                }
                if (octet > 255) {
                    return null;
                }
                result[partIndex++] = (byte) octet;
                start = i + 1;
            }
        }
        return partIndex == 4 ? result : null;
    }

    private static byte[] parseIpv6(String value) {
        byte[] embeddedIpv4 = null;
        String hexPart = value;
        int dotIndex = value.indexOf('.');
        if (dotIndex >= 0) {
            int lastColon = value.lastIndexOf(':');
            if (lastColon < 0 || lastColon > dotIndex) {
                return null;
            }
            embeddedIpv4 = parseIpv4(value.substring(lastColon + 1));
            if (embeddedIpv4 == null) {
                return null;
            }
            // 保留紧邻嵌入式 IPv4 的前置冒号结构（若形如 ::127.0.0.1 则 hexPart 为 "::"）。
            hexPart = (lastColon > 0 && value.charAt(lastColon - 1) == ':')
                    ? value.substring(0, lastColon + 1)
                    : value.substring(0, lastColon);
        }
        int targetHextets = embeddedIpv4 == null ? 8 : 6;
        int doubleColon = hexPart.indexOf("::");
        if (doubleColon >= 0 && hexPart.indexOf("::", doubleColon + 1) >= 0) {
            return null;
        }
        int[] left;
        int[] right;
        if (doubleColon >= 0) {
            String leftPart = hexPart.substring(0, doubleColon);
            String rightPart = hexPart.substring(doubleColon + 2);
            left = parseHextets(leftPart);
            right = parseHextets(rightPart);
            if (left == null || right == null || left.length + right.length >= targetHextets) {
                return null;
            }
        } else {
            left = parseHextets(hexPart);
            if (left == null || left.length != targetHextets) {
                return null;
            }
            right = new int[0];
        }
        byte[] result = new byte[16];
        int offset = 0;
        for (int hextet : left) {
            result[offset++] = (byte) (hextet >> 8);
            result[offset++] = (byte) hextet;
        }
        int zeroGroups = targetHextets - left.length - right.length;
        offset += zeroGroups * 2;
        for (int hextet : right) {
            result[offset++] = (byte) (hextet >> 8);
            result[offset++] = (byte) hextet;
        }
        if (embeddedIpv4 != null) {
            System.arraycopy(embeddedIpv4, 0, result, 12, 4);
        }
        return result;
    }

    private static int[] parseHextets(String segment) {
        if (segment.isEmpty()) {
            return new int[0];
        }
        if (segment.startsWith(":") || segment.endsWith(":")) {
            return null;
        }
        int count = 1;
        for (int i = 0; i < segment.length(); i++) {
            if (segment.charAt(i) == ':') {
                count++;
            }
        }
        if (count > 8) {
            return null;
        }
        int[] hextets = new int[count];
        int idx = 0;
        int start = 0;
        for (int i = 0; i <= segment.length(); i++) {
            if (i == segment.length() || segment.charAt(i) == ':') {
                int len = i - start;
                if (len < 1 || len > 4) {
                    return null;
                }
                int val = 0;
                for (int j = start; j < i; j++) {
                    int digit = hexDigit(segment.charAt(j));
                    if (digit < 0) {
                        return null;
                    }
                    val = (val << 4) | digit;
                }
                hextets[idx++] = val;
                start = i + 1;
            }
        }
        return hextets;
    }

    private static int hexDigit(char ch) {
        if (ch >= '0' && ch <= '9') {
            return ch - '0';
        }
        if (ch >= 'a' && ch <= 'f') {
            return 10 + (ch - 'a');
        }
        if (ch >= 'A' && ch <= 'F') {
            return 10 + (ch - 'A');
        }
        return -1;
    }

    private record Range(byte[] network, int prefixLength) {

        static Range parse(String cidr) {
            int slash = cidr.indexOf('/');
            String addressPart = slash < 0 ? cidr : cidr.substring(0, slash);
            byte[] network = parseLiteral(addressPart);
            if (network == null) {
                throw new IllegalArgumentException("Illegal IP/CIDR: " + cidr);
            }
            int maxPrefix = network.length * 8;
            int prefix = maxPrefix;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(cidr.substring(slash + 1));
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Illegal CIDR prefix: " + cidr, ex);
                }
                if (prefix < 0 || prefix > maxPrefix) {
                    throw new IllegalArgumentException("Illegal CIDR prefix: " + cidr);
                }
            }
            return new Range(network, prefix);
        }

        boolean contains(byte[] address) {
            byte[] candidate = address;
            if (candidate.length != network.length) {
                candidate = mapIpv4(candidate, network.length);
                if (candidate == null) {
                    return false;
                }
            }
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (candidate[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
        }

        /**
         * 兼容 IPv4-mapped IPv6（::ffff:a.b.c.d）与 IPv4 规则互相匹配。
         */
        private static byte[] mapIpv4(byte[] address, int targetLength) {
            if (address.length == 16 && targetLength == 4) {
                for (int i = 0; i < 10; i++) {
                    if (address[i] != 0) {
                        return null;
                    }
                }
                if (address[10] != (byte) 0xFF || address[11] != (byte) 0xFF) {
                    return null;
                }
                return new byte[]{address[12], address[13], address[14], address[15]};
            }
            if (address.length == 4 && targetLength == 16) {
                byte[] mapped = new byte[16];
                mapped[10] = (byte) 0xFF;
                mapped[11] = (byte) 0xFF;
                System.arraycopy(address, 0, mapped, 12, 4);
                return mapped;
            }
            return null;
        }
    }
}
