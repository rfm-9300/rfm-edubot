# R8 rules for the release build. Libraries ship their own consumer rules; these cover what
# reflection reaches that they do not. If a release build crashes where debug does not, look here.

# kotlinx.serialization: the generated serializers and companions are found by name.
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor's engines name optional JVM classes that are not on Android.
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn io.netty.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Tink (behind androidx.security:security-crypto, which keeps the sign-in token): its classes name
# errorprone's compile-time annotations, which are not packaged, and its lite protobuf messages
# are read by reflection on their fields.
-dontwarn com.google.errorprone.annotations.**
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
