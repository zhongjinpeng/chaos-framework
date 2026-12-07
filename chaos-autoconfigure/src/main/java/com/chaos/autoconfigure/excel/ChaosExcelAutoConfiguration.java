package com.chaos.autoconfigure.excel;

import com.chaos.core.dict.DictionaryProvider;
import com.chaos.core.importing.ImportSourceFactory;
import com.chaos.excel.mapping.ExcelDictionaryBridge;
import com.chaos.excel.support.ExcelImportSourceFactory;
import com.chaos.excel.support.ExcelImportSupport;
import com.chaos.web.http.ExcelImportUploads;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Excel 导入导出能力自动装配。
 *
 * <p>仅在 classpath 存在 chaos-excel 时注册暂存端口默认实现；只有同时存在 chaos-web 时才注册
 * MultipartFile 上传适配器。业务项目可通过自定义同类型 Bean 覆盖默认实现。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@ConditionalOnClass(ExcelImportSupport.class)
public class ChaosExcelAutoConfiguration {

    /**
     * 注册默认的 Excel 导入源工厂，负责把上传内容暂存为可流式读取的导入源。
     *
     * <p>业务自定义 {@link ImportSourceFactory} 时本方法让位。</p>
     *
     * @return 默认导入源工厂
     */
    @Bean
    @ConditionalOnMissingBean(ImportSourceFactory.class)
    public ImportSourceFactory excelImportSourceFactory() {
        return new ExcelImportSourceFactory();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ExcelImportUploads.class)
    static class UploadConfiguration {

        @Bean
        @ConditionalOnMissingBean(ExcelImportUploads.class)
        ExcelImportUploads excelImportUploads(ImportSourceFactory sourceFactory) {
            return new ExcelImportUploads(sourceFactory);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({DictionaryProvider.class, ExcelDictionaryBridge.class})
    static class DictionaryConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosExcelDictionaryBridgeInitializer")
        SmartInitializingSingleton chaosExcelDictionaryBridgeInitializer(
                ObjectProvider<DictionaryProvider> dictionaryProviders) {
            return () -> ExcelDictionaryBridge.registerProviderSource(
                    () -> dictionaryProviders.orderedStream().toList());
        }
    }
}
