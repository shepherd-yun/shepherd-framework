package com.shepherdyun.boot.audit;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 比较对象改动前后的指定字段。只有显式列出的字段会被记录，密码等敏感字段不会误入日志。
 *
 * <pre>{@code
 * private static final FieldDiff<Order> DIFF = FieldDiff.<Order>builder()
 *         .field("status", "状态", Order::getStatus, OrderStatus::getLabel)
 *         .field("amount", "金额", Order::getAmount)
 *         .masked("phone", "手机号", Order::getPhone)
 *         .build();
 *
 * var before = DIFF.snapshot(order);
 * // ... 修改 order 并保存
 * OperationLogContext.changes(before.compareTo(order));
 * }</pre>
 *
 * <p>刻意不提供「直接比较两个对象」的方法：查出对象后原地修改，再拿它和自己比永远是无变化；
 * 而 MyBatis 一级缓存会让同一事务里的两次查询返回同一个实例，这个坑很难察觉。
 *
 * <p>实例不可变，可存成常量。
 */
public final class FieldDiff<T> {

    private static final String MASK = "***";

    private final List<Field<T>> fields;

    private FieldDiff(List<Field<T>> fields) {
        this.fields = List.copyOf(fields);
    }

    public static <T> Builder<T> builder() {
        return new Builder<>();
    }

    /** 立即取出全部字段的值，之后再修改 source 不影响快照。新增场景传 null。 */
    public Snapshot<T> snapshot(@Nullable T source) {
        return new Snapshot<>(fields, read(fields, source));
    }

    private static <T> List<Value> read(List<Field<T>> fields, @Nullable T source) {
        List<Value> values = new ArrayList<>(fields.size());
        for (Field<T> field : fields) {
            Object raw = source == null ? null : field.getter().apply(source);
            values.add(raw == null
                    ? new Value(null, null, null)
                    : new Value(raw, raw.toString(), field.formatter().apply(raw)));
        }
        return values;
    }

    /** 改动前的字段值。 */
    public static final class Snapshot<T> {

        private final List<Field<T>> fields;
        private final List<Value> before;

        private Snapshot(List<Field<T>> fields, List<Value> before) {
            this.fields = fields;
            this.before = before;
        }

        /**
         * 与改动后的对象比较，只返回变了的字段。删除场景传 null。
         *
         * <p>不要传只填了部分字段的更新对象：没填的字段是 null，会被当成「改成了空」。
         */
        public List<FieldChange> compareTo(@Nullable T after) {
            List<Value> current = read(fields, after);
            List<FieldChange> changes = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                Value oldValue = before.get(i);
                Value newValue = current.get(i);
                if (!oldValue.sameAs(newValue)) {
                    changes.add(new FieldChange(fields.get(i).name(), fields.get(i).label(),
                            oldValue.text(), newValue.text()));
                }
            }
            return List.copyOf(changes);
        }
    }

    public static final class Builder<T> {

        private final List<Field<T>> fields = new ArrayList<>();

        private Builder() {
        }

        /** 记录原值的字符串形式。 */
        public Builder<T> field(String name, String label, Function<? super T, ?> getter) {
            return add(name, label, getter, Object::toString);
        }

        /** 用 formatter 把值转成可读文案，如枚举转中文名。值为 null 时不会调用 formatter。 */
        @SuppressWarnings("unchecked")
        public <V> Builder<T> field(String name, String label, Function<? super T, ? extends V> getter,
                                    Function<? super V, String> formatter) {
            // 安全：formatter 只会收到同一字段 getter 的返回值
            return add(name, label, getter, (Function<Object, String>) formatter);
        }

        /** 只记录「改过」，不记录值，用于手机号、证件号等。 */
        public Builder<T> masked(String name, String label, Function<? super T, ?> getter) {
            return add(name, label, getter, value -> MASK);
        }

        public FieldDiff<T> build() {
            if (fields.isEmpty()) {
                throw new IllegalArgumentException("FieldDiff 至少要指定一个字段");
            }
            Set<String> names = new HashSet<>();
            for (Field<T> field : fields) {
                if (!names.add(field.name())) {
                    throw new IllegalArgumentException("FieldDiff 的字段重复：" + field.name());
                }
            }
            return new FieldDiff<>(fields);
        }

        private Builder<T> add(String name, String label, Function<? super T, ?> getter,
                               Function<Object, String> formatter) {
            fields.add(new Field<>(name, label, getter, formatter));
            return this;
        }
    }

    private record Field<T>(String name, String label, Function<? super T, ?> getter,
                            Function<Object, String> formatter) {
    }

    /** rawText 是取值那一刻的字符串形式。raw 是引用，集合等可变对象被原地修改后只有它还留着旧值。 */
    private record Value(@Nullable Object raw, @Nullable String rawText, @Nullable String text) {

        boolean sameAs(Value other) {
            // 本侧已被原地修改：raw 不再是旧值，不管另一侧是同一实例还是重新查出来的，都只能比文本
            if (raw != null && !Objects.equals(rawText, raw.toString())) {
                return Objects.equals(rawText, other.rawText);
            }
            // equals 会把 1.0 与 1.00 判为不同，而数据库读回的精度常与入参不一致
            if (raw instanceof BigDecimal a && other.raw instanceof BigDecimal b) {
                return a.compareTo(b) == 0;
            }
            return Objects.deepEquals(raw, other.raw);
        }
    }
}
