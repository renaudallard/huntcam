# libVLC calls back into its Java classes from native code.
-keep class org.videolan.libvlc.** { *; }

# libArLink.so finds this class, its natives and callbacks by name.
-keep class com.xlink.arlink.ArLinkApi { *; }
-keep interface com.xlink.arlink.ArLinkApi$Listener { *; }
