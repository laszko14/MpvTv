-dontobfuscate

# for JNI interfacing
-keep class is.xyz.mpv.MPVLib {
	*;
}
-keep class is.xyz.mpv.smb.** {
	*;
}

# smbj finds its event handlers and parts of its event bus by reflection
-keepattributes *Annotation*,Signature
-keep class com.hierynomus.** { *; }
-keep class net.engio.mbassy.** { *; }
# not available on Android and not needed: Kerberos and expression language
-dontwarn org.ietf.jgss.**
-dontwarn javax.el.**
-dontwarn javax.security.auth.**
-dontwarn org.slf4j.impl.**
