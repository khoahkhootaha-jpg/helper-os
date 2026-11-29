-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-keep class com.helperos.app.llm.LlamaNativeBridge { *; }
-keep class com.helperos.app.llm.LlamaNativeBridge$* { *; }

-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn java.awt.**
