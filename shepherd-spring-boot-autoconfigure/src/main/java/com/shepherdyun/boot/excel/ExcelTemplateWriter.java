package com.shepherdyun.boot.excel;

import jakarta.servlet.http.HttpServletResponse;

/**
 * 按 {@code shepherd.excel.template.*} 配置生成导入模板。
 *
 * <p>单独做成 Bean 是因为 {@link ExcelResponses} 是静态工具类，拿不到配置：
 * 它的无 {@code defaultRows} 重载固定用内置默认值，配置写了也不会生效。
 */
public class ExcelTemplateWriter {

    private final ShepherdExcelProperties properties;

    public ExcelTemplateWriter(ShepherdExcelProperties properties) {
        this.properties = properties;
    }

    /** {@code options.rows()} 未设置时回落到 {@code shepherd.excel.template.default-rows}。 */
    public void write(HttpServletResponse response, String fileName,
                      Class<?> head, ExcelTemplateOptions options) {
        ExcelResponses.writeTemplate(response, fileName, head, options,
                properties.getTemplate().getDefaultRows(), properties.getTemplate().getHiddenSheetName());
    }
}
