package com.chaos.service.task;

import com.chaos.core.annotation.Beta;
import com.chaos.core.exception.BizException;
import com.chaos.core.importing.ImportRowHandler;
import com.chaos.core.importing.ImportRowValidator;
import com.chaos.excel.ExcelExports;
import com.chaos.excel.ExcelFile;
import com.chaos.excel.ExcelImports;
import com.chaos.excel.ExcelProcessingException;
import com.chaos.excel.importer.HeaderMismatchException;
import com.chaos.excel.importer.ImportPlan;
import com.chaos.excel.importer.ImportResult;
import com.chaos.excel.support.ExcelImportSupport;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 基于 {@code chaos-excel} 与 {@link FileTaskService} 的异步导入导出模板助手。
 *
 * <p>封装两类高频场景：</p>
 * <ul>
 *     <li>异步导出：支持一次性集合写出与流式分批（{@code SXSSFWorkbook}）写出，自动写入对象存储并统计导出行数；</li>
 *     <li>异步导入（带错误报告回传）：暂存上传流、执行 {@link ImportPlan}，若存在行级错误则自动生成带批注样式的
 *     {@code .xlsx} 错误报告并上传至对象存储供提交人下载，无错误时不产生冗余文件。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ExcelFileTaskHelper {

    /**
     * 默认异步导入文件最大字节数（20 MiB）。
     */
    public static final int DEFAULT_MAX_IMPORT_BYTES = 20 * 1024 * 1024;

    private final FileTaskService fileTaskService;

    private final int maxImportBytes;

    /**
     * 使用默认上传大小上限创建助手。
     *
     * @param fileTaskService 异步文件任务服务
     */
    public ExcelFileTaskHelper(FileTaskService fileTaskService) {
        this(fileTaskService, DEFAULT_MAX_IMPORT_BYTES);
    }

    /**
     * 创建指定上传大小上限的助手。
     *
     * @param fileTaskService 异步文件任务服务
     * @param maxImportBytes 导入文件最大字节数
     */
    public ExcelFileTaskHelper(FileTaskService fileTaskService, int maxImportBytes) {
        this.fileTaskService = Objects.requireNonNull(fileTaskService, "fileTaskService must not be null");
        if (maxImportBytes <= 0) {
            throw new IllegalArgumentException("maxImportBytes must be greater than 0");
        }
        this.maxImportBytes = maxImportBytes;
    }

    /**
     * 提交单 Sheet 异步导出任务。
     *
     * @param taskType 业务任务类型（如 {@code order-export}）
     * @param fileName 导出文件名（自动补齐 {@code .xlsx} 后缀）
     * @param rowType 行模型类型
     * @param rowsSupplier 后台线程执行的数据查询函数
     * @param <T> 行模型类型
     * @return 已提交的文件任务
     */
    public <T> FileTask submitExport(
            String taskType,
            String fileName,
            Class<T> rowType,
            Supplier<? extends Collection<T>> rowsSupplier) {
        Objects.requireNonNull(rowType, "rowType must not be null");
        Objects.requireNonNull(rowsSupplier, "rowsSupplier must not be null");
        return submitBatchExport(
                taskType,
                fileName,
                rowType,
                () -> {
                    Collection<T> rows = Objects.requireNonNull(rowsSupplier.get(), "rows must not be null");
                    return List.of(rows);
                },
                ExcelExports.WriteOptions.defaults());
    }

    /**
     * 提交基于批次迭代器的流式异步导出任务（使用 {@code SXSSFWorkbook} 低内存写出）。
     *
     * @param taskType 业务任务类型
     * @param fileName 导出文件名（自动补齐 {@code .xlsx} 后缀）
     * @param rowType 行模型类型
     * @param batchSupplier 后台线程执行的批次供应函数
     * @param options 工作表名与表头选项
     * @param <T> 行模型类型
     * @return 已提交的文件任务
     */
    public <T> FileTask submitBatchExport(
            String taskType,
            String fileName,
            Class<T> rowType,
            Supplier<? extends Iterable<? extends Collection<T>>> batchSupplier,
            ExcelExports.WriteOptions options) {
        Objects.requireNonNull(rowType, "rowType must not be null");
        Objects.requireNonNull(batchSupplier, "batchSupplier must not be null");
        ExcelExports.WriteOptions effectiveOptions = options == null ? ExcelExports.WriteOptions.defaults() : options;
        String xlsxName = ensureXlsxExtension(fileName, "export.xlsx");
        return fileTaskService.submitExport(taskType, xlsxName, context -> {
            long[] exportedRows = {0L};
            int[] batchIndex = {0};
            Iterable<? extends Collection<T>> rawBatches =
                    Objects.requireNonNull(batchSupplier.get(), "batches must not be null");
            Iterable<Collection<T>> countingBatches = () -> {
                Iterator<? extends Collection<T>> delegate = rawBatches.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public Collection<T> next() {
                        Collection<T> batch = new ArrayList<>(delegate.next());
                        exportedRows[0] += batch.size();
                        batchIndex[0]++;
                        context.progress(Math.min(95, batchIndex[0] * 10));
                        return batch;
                    }
                };
            };
            ExcelExports.writeBatches(context.output(), rowType, countingBatches, effectiveOptions);
            context.message("导出完成，共 " + exportedRows[0] + " 行");
        });
    }

    /**
     * 提交单 Sheet 异步导入任务；若存在行级错误，自动生成 {@code .xlsx} 错误报告并上传到对象存储供下载。
     *
     * @param taskType 业务任务类型（如 {@code customer-import}）
     * @param originalFilename 客户端上传文件名
     * @param upload 上传文件流
     * @param sheetName 工作表名
     * @param rowType 行模型类型
     * @param maxRows 最大数据行数
     * @param maxErrors 最大收集错误数
     * @param validator 行级业务校验器，可为 {@code null}
     * @param handler 行级落库处理器
     * @param <T> 行模型类型
     * @return 已提交的文件任务
     */
    public <T> FileTask submitSingleSheetImport(
            String taskType,
            String originalFilename,
            InputStream upload,
            String sheetName,
            Class<T> rowType,
            int maxRows,
            int maxErrors,
            ImportRowValidator<T> validator,
            ImportRowHandler<T> handler) {
        Objects.requireNonNull(sheetName, "sheetName must not be null");
        Objects.requireNonNull(rowType, "rowType must not be null");
        Objects.requireNonNull(handler, "handler must not be null");
        ImportRowValidator<T> safeValidator = validator == null ? (row, rowNumber) -> { } : validator;
        return submitImport(taskType, originalFilename, upload,
                staged -> ExcelImportSupport.singleSheetPlan(
                        sheetName, rowType, maxRows, maxErrors, safeValidator, handler));
    }

    /**
     * 提交自定义多 Sheet 计划的异步导入任务；若存在行级错误，自动生成并上传 {@code .xlsx} 错误报告。
     *
     * @param taskType 业务任务类型
     * @param originalFilename 客户端上传文件名
     * @param upload 上传文件流
     * @param planFactory 根据暂存文件构建 {@link ImportPlan} 的工厂（可通过 {@link ExcelImports#visibleSheetNames} 动态发现工作表）
     * @return 已提交的文件任务
     */
    public FileTask submitImport(
            String taskType,
            String originalFilename,
            InputStream upload,
            Function<ExcelImports.StagedFile, ImportPlan> planFactory) {
        Objects.requireNonNull(upload, "upload must not be null");
        Objects.requireNonNull(planFactory, "planFactory must not be null");
        String safeUploadName = ensureXlsxExtension(originalFilename, "upload.xlsx");
        String errorReportName = buildErrorReportName(safeUploadName);
        return fileTaskService.submitImport(taskType, upload, errorReportName, context -> {
            context.progress(10);
            try (ExcelImports.StagedFile staged = ExcelImports.stage(
                    safeUploadName, context.input(), ExcelImports.Options.xlsx(maxImportBytes))) {
                context.progress(25);
                ImportPlan plan = Objects.requireNonNull(planFactory.apply(staged), "importPlan must not be null");
                ImportResult result = ExcelImports.execute(staged, plan);
                context.progress(90);
                if (result.hasErrors()) {
                    Optional<ExcelFile> errorFile = result.errorFile();
                    if (errorFile.isPresent()) {
                        errorFile.get().writeTo(context.output());
                    }
                    context.message("导入完成（含错误报告）：总计 " + result.totalRows()
                            + " 行，成功 " + result.successRows()
                            + " 行，失败 " + result.failedRows() + " 行");
                } else {
                    context.message("导入成功：总计 " + result.totalRows()
                            + " 行，成功 " + result.successRows() + " 行");
                }
            } catch (HeaderMismatchException ex) {
                throw new BizException(FileTaskErrorCode.FILE_TASK_RESULT_CONFLICT,
                        "导入文件表头与模板不一致：" + ex.getMessage());
            } catch (ExcelProcessingException ex) {
                throw new BizException(FileTaskErrorCode.FILE_TASK_RESULT_CONFLICT,
                        "导入文件解析失败：" + ex.getMessage());
            }
        }, maxImportBytes);
    }

    private static String ensureXlsxExtension(String fileName, String fallback) {
        if (fileName == null || fileName.isBlank()) {
            return fallback;
        }
        String trimmed = fileName.strip();
        return trimmed.toLowerCase(Locale.ROOT).endsWith(".xlsx") ? trimmed : trimmed + ".xlsx";
    }

    private static String buildErrorReportName(String uploadName) {
        int slash = Math.max(uploadName.lastIndexOf('/'), uploadName.lastIndexOf('\\'));
        String simple = slash >= 0 ? uploadName.substring(slash + 1) : uploadName;
        int dot = simple.lastIndexOf('.');
        String base = dot > 0 ? simple.substring(0, dot) : simple;
        return (base.isBlank() ? "import" : base) + "-导入错误报告.xlsx";
    }
}
