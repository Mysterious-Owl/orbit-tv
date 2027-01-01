# Components are referenced from the manifest and kept automatically.

# Short names for everything, in one package.
-repackageclasses
# Checks that a parameter from Java is not null: Kotlin code calls itself here.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkExpressionValueIsNotNull(...);
    public static void checkParameterIsNotNull(...);
}
