package com.shepherdyun.boot.audit;

import org.jspecify.annotations.Nullable;

/**
 * 一个字段的变更。
 *
 * @param field    字段名，供程序检索
 * @param label    字段的中文名，供页面展示
 * @param oldValue 旧值；新增时为 null
 * @param newValue 新值；删除时为 null
 */
public record FieldChange(String field, String label, @Nullable String oldValue, @Nullable String newValue) {
}
