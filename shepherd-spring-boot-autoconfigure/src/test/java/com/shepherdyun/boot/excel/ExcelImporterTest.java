package com.shepherdyun.boot.excel;

import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExcelImporterTest {

    public static class UserDto {
        @ExcelProperty("姓名")
        @NotBlank(message = "姓名不能为空")
        private String name;

        @ExcelProperty("部门")
        private String deptName;

        public UserDto() {
        }

        public UserDto(String name, String deptName) {
            this.name = name;
            this.deptName = deptName;
        }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDeptName() { return deptName; }
        public void setDeptName(String deptName) { this.deptName = deptName; }
    }

    private static MockMultipartFile xlsx(String fileName, List<UserDto> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FesodSheet.write(out, UserDto.class).sheet("Sheet1").doWrite(rows);
        return new MockMultipartFile("file", fileName,
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                out.toByteArray());
    }

    private ExcelImporter importer(Validator validator) {
        ShepherdExcelProperties props = new ShepherdExcelProperties();
        props.setBatchSize(2);
        return new ExcelImporter(props, validator);
    }

    @Test
    void reads_rows_in_batches_and_reports_success() {
        List<List<UserDto>> batches = new ArrayList<>();
        var file = xlsx("users.xlsx", List.of(
                new UserDto("张三", "研发部"),
                new UserDto("李四", "市场部"),
                new UserDto("王五", "运维部")));

        ExcelImportResult<UserDto> r =
                importer(null).read(file, UserDto.class, b -> batches.add(List.copyOf(b)));

        assertThat(r.total()).isEqualTo(3);
        assertThat(r.succeeded()).isEqualTo(3);
        assertThat(r.failed()).isZero();
        assertThat(batches).as("batchSize=2 → 2 批").hasSize(2);
        assertThat(batches.get(0)).extracting(UserDto::getName).containsExactly("张三", "李四");
    }

    @Test
    void rows_failing_validation_are_reported_and_never_reach_the_consumer() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            List<UserDto> consumed = new ArrayList<>();
            var file = xlsx("users.xlsx", List.of(
                    new UserDto("张三", "研发部"),
                    new UserDto("", "市场部")));

            ExcelImportResult<UserDto> r = importer(factory.getValidator())
                    .read(file, UserDto.class, consumed::addAll);

            assertThat(r.total()).isEqualTo(2);
            assertThat(r.succeeded()).isEqualTo(1);
            assertThat(r.failed()).isEqualTo(1);
            assertThat(r.errors()).singleElement().satisfies(e -> {
                assertThat(e.rowNum()).as("表头第 1 行，第 2 条数据是第 3 行").isEqualTo(3);
                assertThat(e.column()).isEqualTo("name");
                assertThat(e.message()).isEqualTo("姓名不能为空");
            });
            assertThat(consumed).extracting(UserDto::getName).containsExactly("张三");
        }
    }

    public static class StrictDto {
        @ExcelProperty("姓名")
        @NotBlank(message = "姓名不能为空")
        private String name;

        @ExcelProperty("部门")
        @NotBlank(message = "部门不能为空")
        private String deptName;

        @ExcelProperty("备注")
        private String remark;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDeptName() { return deptName; }
        public void setDeptName(String deptName) { this.deptName = deptName; }
        public String getRemark() { return remark; }
        public void setRemark(String remark) { this.remark = remark; }
    }

    /** failed 数的是行不是错误条数，否则一行错两个字段时 succeeded + failed 会大于 total。 */
    @Test
    void a_row_with_several_violations_counts_as_one_failed_row() {
        StrictDto bad = new StrictDto();
        bad.setRemark("姓名和部门都没填");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FesodSheet.write(out, StrictDto.class).sheet("Sheet1").doWrite(List.of(bad));

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            ExcelImportResult<StrictDto> r = importer(factory.getValidator()).read(
                    new java.io.ByteArrayInputStream(out.toByteArray()), StrictDto.class, b -> { });

            assertThat(r.errors()).as("两个字段的原因都要告诉用户").hasSize(2);
            assertThat(r.failed()).isEqualTo(1);
            assertThat(r.succeeded() + r.failed()).isEqualTo(r.total());
        }
    }

    @Test
    void rejects_unsupported_extension_before_parsing() {
        var file = new MockMultipartFile("file", "users.pdf", "application/pdf", new byte[]{1, 2, 3});

        assertThatThrownBy(() -> importer(null).read(file, UserDto.class, b -> { }))
                .isInstanceOf(ExcelException.class)
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.UNSUPPORTED_FORMAT);
    }

    @Test
    void rejects_a_file_with_no_data_rows() {
        var file = xlsx("users.xlsx", List.of());

        assertThatThrownBy(() -> importer(null).read(file, UserDto.class, b -> { }))
                .isInstanceOf(ExcelException.class)
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.EMPTY_FILE);
    }

    @Test
    void wraps_corrupt_file_into_parse_failed_keeping_the_cause() throws Exception {
        // 注意：随便一串非 Excel 字节不会触发解析失败——Fesod 按魔数嗅探格式，
        // 认不出 xls/xlsx 时回落成 CSV 解析，结果是「0 行」而非异常。
        // 要测 PARSE_FAILED 必须给出「自称 OOXML 但结构损坏」的字节：截断一个真实 xlsx。
        byte[] intact = xlsx("users.xlsx", List.of(new UserDto("张三", "研发部"))).getBytes();
        byte[] truncated = java.util.Arrays.copyOf(intact, intact.length / 2);
        var file = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                truncated);

        assertThatThrownBy(() -> importer(null).read(file, UserDto.class, b -> { }))
                .isInstanceOf(ExcelException.class)
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.PARSE_FAILED)
                .hasCauseInstanceOf(Exception.class);
    }

    /** 批次边读边提交：超限若读到才发现，前面的已入库，用户按提示拆分重传就会重复导入。 */
    @Test
    void a_file_over_the_row_limit_is_refused_before_anything_is_consumed() {
        ShepherdExcelProperties props = new ShepherdExcelProperties();
        props.setBatchSize(1);
        props.setMaxRows(2);
        List<UserDto> consumed = new ArrayList<>();
        var file = xlsx("users.xlsx", List.of(
                new UserDto("张三", "a"), new UserDto("李四", "b"), new UserDto("王五", "c")));

        assertThatThrownBy(() -> new ExcelImporter(props, null).read(file, UserDto.class, consumed::addAll))
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.TOO_MANY_ROWS);
        assertThat(consumed).isEmpty();
    }

    public static class QuantityDto {
        @ExcelProperty("数量") private Integer quantity;

        public Integer getQuantity() { return quantity; }
        public void setQuantity(Integer quantity) { this.quantity = quantity; }
    }

    @Test
    void an_unconvertible_cell_is_refused_before_anything_is_consumed() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FesodSheet.write(out).head(List.of(List.of("数量"))).sheet("Sheet1")
                .doWrite(List.of(List.of("1"), List.of("2"), List.of("三个")));
        ShepherdExcelProperties props = new ShepherdExcelProperties();
        props.setBatchSize(1);
        List<QuantityDto> consumed = new ArrayList<>();

        assertThatThrownBy(() -> new ExcelImporter(props, null).read(
                new java.io.ByteArrayInputStream(out.toByteArray()), QuantityDto.class, consumed::addAll))
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.PARSE_FAILED);
        assertThat(consumed).isEmpty();
    }

    /** 转存的临时文件不带后缀，格式仍要靠内容识别。 */
    @Test
    void csv_is_still_recognised() {
        var file = new MockMultipartFile("file", "users.csv", "text/csv",
                "姓名,部门\n张三,研发部\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        List<UserDto> consumed = new ArrayList<>();

        importer(null).read(file, UserDto.class, consumed::addAll);

        assertThat(consumed).extracting(UserDto::getName).containsExactly("张三");
    }

    /** Fesod 默认跳过空行且不回调，按数据条数推算行号会偏小，用户照着报错找不到那一行。 */
    @Test
    void row_numbers_match_the_sheet_even_after_blank_rows() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            var sheet = wb.createSheet();
            var head = sheet.createRow(0);
            head.createCell(0).setCellValue("姓名");
            head.createCell(1).setCellValue("部门");
            sheet.createRow(1).createCell(0).setCellValue("张三");
            // 第 3、4 行留空
            sheet.createRow(4).createCell(1).setCellValue("市场部");
            wb.write(out);
        }

        assertThat(errorRows(out.toByteArray(), UserDto.class)).containsExactly(5);
    }

    /**
     * 已知限制：CSV 里什么都没有的空行在解析器层就被丢弃，不计入行号。让解析器保留它们的话，
     * Fesod 会当成数据行回调，文件末尾多一个空行就多导入一条全空数据，比行号偏小更糟。
     */
    @Test
    void csv_blank_lines_are_not_counted_in_row_numbers() {
        byte[] csv = "姓名,部门\n张三,研发部\n\n\n,市场部\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(errorRows(csv, UserDto.class)).containsExactly(3);
    }

    public static class TwoRowHeadDto {
        @ExcelProperty({"用户", "姓名"})
        @NotBlank(message = "姓名不能为空")
        private String name;

        @ExcelProperty({"用户", "部门"})
        private String deptName;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDeptName() { return deptName; }
        public void setDeptName(String deptName) { this.deptName = deptName; }
    }

    @Test
    void row_numbers_account_for_a_multi_row_head() {
        TwoRowHeadDto bad = new TwoRowHeadDto();
        bad.setDeptName("市场部");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FesodSheet.write(out, TwoRowHeadDto.class).sheet("Sheet1").doWrite(List.of(bad));

        assertThat(errorRows(out.toByteArray(), TwoRowHeadDto.class)).containsExactly(3);
    }

    private <T> List<Integer> errorRows(byte[] file, Class<T> head) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            return importer(factory.getValidator())
                    .read(new java.io.ByteArrayInputStream(file), head, batch -> { })
                    .errors().stream().map(ExcelRowError::rowNum).toList();
        }
    }
}
