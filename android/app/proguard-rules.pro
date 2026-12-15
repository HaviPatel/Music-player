# Components referenced from the manifest (services, receivers, activity, application)
# are kept automatically by AAPT-generated rules. Nothing here uses reflection.

# ONNX Runtime (3D covers): its native code finds these Java classes by name.
-keep class ai.onnxruntime.** { *; }

# Keep line numbers so crash stack traces from release builds stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
