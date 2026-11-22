# Consumer ProGuard rules for core:security

-keepattributes *Annotation*, Signature
-keepclassmembers class * {
    @javax.inject.Inject <init>(...);
}
