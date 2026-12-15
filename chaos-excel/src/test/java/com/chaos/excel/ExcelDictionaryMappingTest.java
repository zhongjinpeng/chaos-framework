package com.chaos.excel;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.context.RequestContext;
import com.chaos.core.dict.DictEnum;
import com.chaos.core.dict.DictItem;
import com.chaos.core.dict.DictionaryProvider;
import com.chaos.excel.annotation.ExcelColumn;
import com.chaos.excel.importer.ErrorPolicy;
import com.chaos.excel.importer.ImportPlan;
import com.chaos.excel.importer.ImportResult;
import com.chaos.excel.importer.SheetImportSpec;
import com.chaos.excel.mapping.ExcelDictionaryBridge;
import com.chaos.excel.mapping.RowMappingException;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link ExcelColumn#dictType()} 与 {@link ExcelDictionaryBridge} 导入导出字典转换测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ExcelDictionaryMappingTest {

    @AfterEach
    void tearDown() {
        ExcelDictionaryBridge.clearProviders();
        RequestContext.clear();
    }

    @Test
    void shouldExportLabelsAndImportCodesWithTenantAwareDictionaryProvider() throws Exception {
        DictionaryProvider provider = new DictionaryProvider() {
            @Override
            public List<DictItem> items(String type) {
                return items(type, "", Locale.getDefault());
            }

            @Override
            public List<DictItem> items(String type, String tenantId, Locale locale) {
                if ("order_status".equals(type)) {
                    String paidLabel = "tenant-vip".equals(tenantId) ? "尊享已付" : "已支付";
                    return List.of(
                            new DictItem("PAID", paidLabel, 1),
                            new DictItem("CREATED", "待支付", 2));
                }
                if ("priority".equals(type)) {
                    return List.of(
                            new DictItem("1", "高", 1),
                            new DictItem("2", "普通", 2));
                }
                return List.of();
            }
        };
        ExcelDictionaryBridge.registerProviders(List.of(provider));
        RequestContext.setTenantId("tenant-vip");

        OrderRow source = new OrderRow("ORD-1", "PAID", 1, PayChannel.WECHAT);
        ExcelDocument exported = ExcelExports.write("orders", OrderRow.class, List.of(source));

        try (ExcelImports.StagedFile rawStaged = ExcelImports.stage(
                "orders.xlsx", new ByteArrayInputStream(exported.content()), ExcelImports.Options.xlsx(1024 * 1024))) {
            List<RawOrderRow> rawRows = ExcelImports.read(rawStaged, RawOrderRow.class);
            assertThat(rawRows).hasSize(1);
            assertThat(rawRows.get(0).status).isEqualTo("尊享已付");
            assertThat(rawRows.get(0).priority).isEqualTo("高");
            assertThat(rawRows.get(0).payChannel).isEqualTo("微信支付");
        }

        try (ExcelImports.StagedFile staged = ExcelImports.stage(
                "orders.xlsx", new ByteArrayInputStream(exported.content()), ExcelImports.Options.xlsx(1024 * 1024))) {
            List<OrderRow> imported = ExcelImports.read(staged, OrderRow.class);
            assertThat(imported).hasSize(1);
            assertThat(imported.get(0).orderNo).isEqualTo("ORD-1");
            assertThat(imported.get(0).status).isEqualTo("PAID");
            assertThat(imported.get(0).priority).isEqualTo(1);
            assertThat(imported.get(0).payChannel).isEqualTo(PayChannel.WECHAT);
        }
    }

    @Test
    void shouldCollectRowErrorWhenDictionaryLabelIsUnknown() throws Exception {
        ExcelDictionaryBridge.registerProviders(List.of(type -> "order_status".equals(type)
                ? List.of(new DictItem("PAID", "已支付", 1))
                : List.of()));

        RawOrderRow bad = new RawOrderRow("ORD-2", "未知状态", "1", "微信支付");
        ExcelDocument invalidDoc = ExcelExports.write("bad-orders", RawOrderRow.class, List.of(bad));

        List<OrderRow> accepted = new ArrayList<>();
        ImportPlan plan = ImportPlan.builder()
                .sheet(SheetImportSpec.builder("Sheet1", OrderRow.class)
                        .handler((row, rowNumber) -> accepted.add(row))
                        .build())
                .errorPolicy(ErrorPolicy.collect(10))
                .build();

        try (ExcelImports.StagedFile staged = ExcelImports.stage(
                "bad-orders.xlsx", new ByteArrayInputStream(invalidDoc.content()), ExcelImports.Options.xlsx(1024 * 1024))) {
            ImportResult result = ExcelImports.execute(staged, plan);
            assertThat(accepted).isEmpty();
            assertThat(result.failedRows()).isEqualTo(1);
            assertThat(result.errors()).hasSize(1);
            assertThat(result.errors().get(0).code()).isEqualTo(RowMappingException.CODE_DICT);
            assertThat(result.errors().get(0).columnName()).isEqualTo("状态");
        }
    }

    public enum PayChannel implements DictEnum {
        WECHAT("WX", "微信支付"),
        ALIPAY("ALI", "支付宝");

        private final String code;
        private final String label;

        PayChannel(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String label() {
            return label;
        }
    }

    public static class OrderRow {
        @ExcelColumn(name = "单号", required = true)
        public String orderNo;

        @ExcelColumn(name = "状态", dictType = "order_status", required = true)
        public String status;

        @ExcelColumn(name = "优先级", dictType = "priority")
        public Integer priority;

        @ExcelColumn(name = "支付渠道", dictType = "pay_channel")
        public PayChannel payChannel;

        public OrderRow() {
        }

        public OrderRow(String orderNo, String status, Integer priority, PayChannel payChannel) {
            this.orderNo = orderNo;
            this.status = status;
            this.priority = priority;
            this.payChannel = payChannel;
        }
    }

    public static class RawOrderRow {
        @ExcelColumn(name = "单号")
        public String orderNo;

        @ExcelColumn(name = "状态")
        public String status;

        @ExcelColumn(name = "优先级")
        public String priority;

        @ExcelColumn(name = "支付渠道")
        public String payChannel;

        public RawOrderRow() {
        }

        public RawOrderRow(String orderNo, String status, String priority, String payChannel) {
            this.orderNo = orderNo;
            this.status = status;
            this.priority = priority;
            this.payChannel = payChannel;
        }
    }
}
