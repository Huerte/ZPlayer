# The source is public, so names are left as they are: crash reports stay readable.
-dontobfuscate

# libVLC's native code finds its Java classes, methods and fields by name.
-keep class org.videolan.** { *; }

# The open screens are saved as serialized objects.
-keep class app.myplayer.ui.Screen$* { *; }
