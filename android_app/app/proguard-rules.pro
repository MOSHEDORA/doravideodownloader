# Keep youtubedl-android and Jackson reflection classes intact
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-keep class fi.iki.elonen.** { *; }
-keep class com.jcraft.jsch.** { *; }
-dontwarn org.ietf.jgss.**
