package com.chaos.codegen.schema;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数据库列元数据模型（支持从列注释提取 {@code @dict}、{@code @sensitive}、{@code @encrypted}、{@code @blindIndex} 标签）。
 *
 * @param columnName 原始数据库列名
 * @param fieldName 映射后的 Java 字段名（小驼峰）
 * @param javaType Java 类型简名（如 {@code String}、{@code Long}、{@code BigDecimal}）
 * @param javaImport 需要导入的完整类名（{@code java.lang.*} 为空串）
 * @param primaryKey 是否为主键列
 * @param nullable 是否允许为空
 * @param maxLength 字符最大长度（未知时为 {@code 0}）
 * @param comment 清理元数据标签后的可读列注释
 * @param dictType 字典类型编码（来自 {@code @dict(code)}，未标注时为空）
 * @param sensitiveStrategy 脱敏策略枚举名（来自 {@code @sensitive(PHONE)} 等，未标注时为空）
 * @param encrypted 是否启用存储透明加解密（来自 {@code @encrypted}）
 * @param blindIndexSource 盲索引源明文字段名（来自 {@code @blindIndex(field)}，未标注时为空）
 * @author Michael
 * @since 1.0.0
 */
public record ColumnModel(
        String columnName,
        String fieldName,
        String javaType,
        String javaImport,
        boolean primaryKey,
        boolean nullable,
        int maxLength,
        String comment,
        Optional<String> dictType,
        Optional<String> sensitiveStrategy,
        boolean encrypted,
        Optional<String> blindIndexSource
) {

    private static final Set<String> INFRASTRUCTURE_COLUMNS = Set.of(
            "created_at", "updated_at", "created_by", "updated_by", "deleted", "version", "tenant_id"
    );

    private static final Pattern DICT_TAG = Pattern.compile("(?i)@dict\\s*\\(\\s*[\"']?([A-Za-z0-9_.:-]+)[\"']?\\s*\\)");

    private static final Pattern SENSITIVE_TAG = Pattern.compile(
            "(?i)@sensitive(?:\\s*\\(\\s*[\"']?([A-Za-z0-9_-]+)[\"']?\\s*\\))?(?![A-Za-z0-9_])");

    private static final Pattern ENCRYPTED_TAG = Pattern.compile("(?i)@encrypted(?![A-Za-z0-9_(])");

    private static final Pattern BLIND_INDEX_TAG = Pattern.compile(
            "(?i)@blindIndex\\s*\\(\\s*[\"']?([A-Za-z0-9_]+)[\"']?\\s*\\)");

    private static final DefaultNamingStrategy FIELD_NAMING = new DefaultNamingStrategy();

    public ColumnModel {
        Objects.requireNonNull(columnName, "columnName must not be null");
        Objects.requireNonNull(fieldName, "fieldName must not be null");
        Objects.requireNonNull(javaType, "javaType must not be null");
        javaImport = javaImport == null ? "" : javaImport.strip();
        String rawComment = comment == null ? "" : comment.strip();
        ParsedCommentTags parsed = parseCommentTags(rawComment);
        dictType = normalizeOptional(dictType).or(() -> parsed.dictType);
        sensitiveStrategy = normalizeOptional(sensitiveStrategy)
                .map(ColumnModel::normalizeSensitiveStrategy)
                .or(() -> parsed.sensitiveStrategy);
        encrypted = encrypted || parsed.encrypted;
        blindIndexSource = normalizeOptional(blindIndexSource)
                .map(ColumnModel::normalizeFieldRef)
                .or(() -> parsed.blindIndexSource);
        comment = parsed.cleanedComment.isBlank() ? fieldName : parsed.cleanedComment;
    }

    /**
     * 兼容 8 参数构造器，自动从 {@code comment} 提取列级元数据标签。
     *
     * @param columnName 原始数据库列名
     * @param fieldName Java 字段名
     * @param javaType Java 类型简名
     * @param javaImport 需要导入的完整类名
     * @param primaryKey 是否主键
     * @param nullable 是否可空
     * @param maxLength 最大字符长度
     * @param comment 原始列注释（可含 {@code @dict}、{@code @sensitive}、{@code @encrypted}、{@code @blindIndex}）
     */
    public ColumnModel(
            String columnName,
            String fieldName,
            String javaType,
            String javaImport,
            boolean primaryKey,
            boolean nullable,
            int maxLength,
            String comment) {
        this(
                columnName,
                fieldName,
                javaType,
                javaImport,
                primaryKey,
                nullable,
                maxLength,
                comment,
                Optional.empty(),
                Optional.empty(),
                false,
                Optional.empty());
    }

    /**
     * 是否为框架统一维护的审计/租户/乐观锁/逻辑删除基础列。
     *
     * @return 基础列返回 {@code true}
     */
    public boolean isFrameworkManagedColumn() {
        return INFRASTRUCTURE_COLUMNS.contains(columnName.toLowerCase(Locale.ROOT));
    }

    /**
     * 是否为自动派生维护的独立盲索引列。
     *
     * @return 独立盲索引列返回 {@code true}
     */
    public boolean isDedicatedBlindIndex() {
        return blindIndexSource.isPresent() && !blindIndexSource.get().equals(fieldName);
    }

    /**
     * 是否为业务输入可变字段（非主键、非框架自动填充列且非独立盲索引列）。
     *
     * @return 业务可写字段返回 {@code true}
     */
    public boolean isBusinessEditable() {
        return !primaryKey && !isFrameworkManagedColumn() && !isDedicatedBlindIndex();
    }

    /**
     * 是否适合提取为分页查询对象的可选筛选条件字段。
     *
     * @return 可作为分页查询筛选条件时返回 {@code true}
     */
    public boolean isPageFilterCandidate() {
        if (!isBusinessEditable() || encrypted) {
            return false;
        }
        if (dictType.isPresent() || "Boolean".equals(javaType)) {
            return true;
        }
        if ("String".equals(javaType)) {
            return maxLength == 0 || maxLength <= 255;
        }
        if ("Integer".equals(javaType)) {
            String lower = columnName.toLowerCase(Locale.ROOT);
            return lower.contains("status")
                    || lower.contains("state")
                    || lower.contains("type")
                    || lower.contains("enabled")
                    || lower.contains("category")
                    || lower.contains("level");
        }
        return false;
    }

    private static Optional<String> normalizeOptional(Optional<String> candidate) {
        if (candidate == null || candidate.isEmpty()) {
            return Optional.empty();
        }
        String trimmed = candidate.get().strip();
        return trimmed.isEmpty() ? Optional.empty() : Optional.of(trimmed);
    }

    private static String normalizeFieldRef(String rawField) {
        String trimmed = rawField.strip();
        return trimmed.contains("_") ? FIELD_NAMING.columnToFieldName(trimmed) : trimmed;
    }

    private static String normalizeSensitiveStrategy(String rawStrategy) {
        if (rawStrategy == null || rawStrategy.isBlank()) {
            return "SECRET";
        }
        String upper = rawStrategy.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (upper) {
            case "PHONE", "TEL", "TELEPHONE", "MOBILE" -> "MOBILE";
            case "IDCARD", "ID_CARD" -> "ID_CARD";
            case "BANKCARD", "BANK_CARD" -> "BANK_CARD";
            case "MAIL", "EMAIL" -> "EMAIL";
            case "USERNAME", "REAL_NAME", "FULL_NAME", "NAME" -> "NAME";
            case "ADDR", "ADDRESS" -> "ADDRESS";
            case "PASSWORD", "TOKEN", "KEY", "SECRET" -> "SECRET";
            case "CUSTOM" -> "CUSTOM";
            default -> upper;
        };
    }

    private static ParsedCommentTags parseCommentTags(String rawComment) {
        if (rawComment.isEmpty()) {
            return new ParsedCommentTags("", Optional.empty(), Optional.empty(), false, Optional.empty());
        }
        String working = rawComment;

        Optional<String> dict = Optional.empty();
        Matcher dictMatcher = DICT_TAG.matcher(working);
        if (dictMatcher.find()) {
            dict = Optional.of(dictMatcher.group(1).strip());
            working = dictMatcher.replaceAll("");
        }

        Optional<String> sensitive = Optional.empty();
        Matcher sensitiveMatcher = SENSITIVE_TAG.matcher(working);
        if (sensitiveMatcher.find()) {
            sensitive = Optional.of(normalizeSensitiveStrategy(sensitiveMatcher.group(1)));
            working = sensitiveMatcher.replaceAll("");
        }

        boolean isEncrypted = false;
        Matcher encryptedMatcher = ENCRYPTED_TAG.matcher(working);
        if (encryptedMatcher.find()) {
            isEncrypted = true;
            working = encryptedMatcher.replaceAll("");
        }

        Optional<String> blindIndex = Optional.empty();
        Matcher blindMatcher = BLIND_INDEX_TAG.matcher(working);
        if (blindMatcher.find()) {
            blindIndex = Optional.of(normalizeFieldRef(blindMatcher.group(1)));
            working = blindMatcher.replaceAll("");
        }

        String cleaned = working.replaceAll("\\s{2,}", " ").strip();
        return new ParsedCommentTags(cleaned, dict, sensitive, isEncrypted, blindIndex);
    }

    private record ParsedCommentTags(
            String cleanedComment,
            Optional<String> dictType,
            Optional<String> sensitiveStrategy,
            boolean encrypted,
            Optional<String> blindIndexSource
    ) {
    }
}
