-dontobfuscate

-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep class hev.htproxy.TProxyService { *; }
-keepclasseswithmembers,includedescriptorclasses class hev.htproxy.TProxyService {
    native <methods>;
}
-keep class dev.amirzr.flutter_v2ray_client.v2ray.core.HevTunCore { *; }

-keep class dev.zeptun.Zeptun { *; }
-keepclasseswithmembers,includedescriptorclasses class dev.zeptun.Zeptun {
    native <methods>;
}

-keep class org.bouncycastle.crypto.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

-keepclassmembers class dev.vexa.vpn.** {
    *** Companion;
}
-keep @kotlinx.serialization.Serializable class dev.vexa.vpn.** { *; }

-allowaccessmodification





-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**

-keep class org.infradead.libopenconnect.** { *; }
-keep class dev.vexa.vpn.core.OpenConnectController { *; }
-keep class dev.vexa.vpn.core.OpenConnectController$* { *; }

-dontwarn com.google.zxing.**
-keep class com.google.zxing.qrcode.** { *; }
-keep class com.google.zxing.MultiFormatReader { *; }
-keep class com.google.zxing.PlanarYUVLuminanceSource { *; }
-keep class com.google.zxing.RGBLuminanceSource { *; }
-keep class com.google.zxing.common.HybridBinarizer { *; }

# JNI cores are downloaded into the core store and loaded with
# System.load; their native methods bind by exact class/name.
-keep class dev.vexa.vpn.core.RakhshNativeBridge { *; }
-keep class dev.vexa.vpn.scan.DnsScanNative { *; }
-keep class dev.vexa.vpn.scan.ScanProtector { *; }
