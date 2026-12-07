package com.chaos.codegen;

/**
 * 代码生成器支持的架构风格。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ArchitectureStyle {
    /**
     * DDD 六边形整洁架构（生成 Aggregate、Repository、PO、Converter、RepositoryImpl、Command、Query、Result、ApplicationService、Controller）。
     */
    DDD,
    /**
     * 传统经典分层 CRUD 架构（生成 Entity、DTO、VO、Mapper、Service、ServiceImpl、Controller）。
     */
    LAYERED
}
