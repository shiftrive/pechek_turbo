# No custom reflection or serialization is used by the app.

# JNI entry points use the Kotlin class and method names.
-keep class pechek.turbo.printer.ethernet.NativeDirectTcp { native <methods>; }
