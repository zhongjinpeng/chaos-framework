package com.chaos.excel.internal.poi;

import java.nio.file.Path;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;

/**
 * 以只读方式打开暂存文件的 {@link OPCPackage}。
 *
 * <p>{@code OPCPackage.open(File)} 默认是读写模式，{@code close()} 会把整个包重新压缩写回原文件：暂存文件的大小和摘要
 * 随之改变，每次读取都多一轮解压加压缩，并发读同一个文件时还可能读到写了一半的内容。只读包关闭时必须调用
 * {@link OPCPackage#revert()}，调用 {@code close()} 只会打一条告警再执行同样的操作。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class ReadOnlyPackage implements AutoCloseable {

    private final OPCPackage delegate;

    private ReadOnlyPackage(OPCPackage delegate) {
        this.delegate = delegate;
    }

    static ReadOnlyPackage open(Path path) throws InvalidFormatException {
        return new ReadOnlyPackage(OPCPackage.open(path.toFile(), PackageAccess.READ));
    }

    OPCPackage get() {
        return delegate;
    }

    @Override
    public void close() {
        delegate.revert();
    }
}
