# LiteRT / TensorFlow Lite uses JNI and reflection.
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
# kotlinx.serialization: keep generated serializers of our DTOs.
-keepclassmembers @kotlinx.serialization.Serializable class com.guardiantour.app.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
