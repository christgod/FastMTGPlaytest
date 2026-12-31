# Shrink only; readable names make crash reports useful.
-dontobfuscate
# Forge creates its card effects, triggers and costs by reflection.
-keep class forge.** { *; }
-keep class org.tinylog.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
# Desktop and server code that Forge's libraries mention but this app never runs.
-dontwarn **

# Called by reflection through the event bus (Series.Pacer).
-keepclassmembers class app.fastmtgplaytest.** { @com.google.common.eventbus.Subscribe <methods>; }
