# youtubedl-android parses yt-dlp's JSON into its own classes with Jackson (reflection),
# so R8 must not rename or strip them.
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-dontwarn com.fasterxml.jackson.**
