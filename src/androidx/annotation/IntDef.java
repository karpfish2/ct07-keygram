package androidx.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Заглушка вместо AndroidX: нужна только чтобы скомпилировать TdApi.java (аннотация живёт лишь в исходнике). */
@Retention(RetentionPolicy.SOURCE)
public @interface IntDef {
    int[] value() default {};
    boolean flag() default false;
    boolean open() default false;
}
