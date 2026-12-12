# DriveTube only shrinks to trim the very large Anthropic SDK (learning buddy). Nothing is
# renamed, and every other class (the app, NewPipe, Rhino, Media3, Jackson, Kotlin, ...) is kept
# whole, because several of them use reflection.
-dontobfuscate

# Keep everything except the Anthropic SDK itself. Its shrinking rules ship inside the SDK
# (META-INF/proguard/anthropic-java-core.pro) and are applied automatically.
-keep class !com.anthropic.**,** { *; }
-keep interface !com.anthropic.**,** { *; }
-keep enum !com.anthropic.**,** { *; }
-keepattributes *

# Optional pieces some libraries refer to but don't need on Android.
-ignorewarnings
