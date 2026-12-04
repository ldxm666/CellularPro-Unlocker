# The framework loads the entry class by name from META-INF/xposed/java_init.list.
-keep class com.abusegpt.cellularpro.unlock.CellularVipModule { *; }
-keepclassmembers class * extends io.github.libxposed.api.XposedModule { *; }
