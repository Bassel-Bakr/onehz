# Services are instantiated by name from the manifest (AAPT keeps them too; explicit for clarity).
-keep class io.github.nevesz.onehz.engine.OneHzKeepAliveService { *; }
-keep class io.github.nevesz.onehz.access.OneHzAccessibilityService { *; }
-keep class io.github.nevesz.onehz.access.MediaAccessService { *; }

# AIDL / Binder plumbing
-keep class * extends android.os.Binder { *; }
-keep class * implements android.os.IInterface { *; }
-keepclassmembers class * implements android.os.IInterface {
    public static ** asInterface(android.os.IBinder);
    public static ** Stub;
}

# Reflection-friendly metadata
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod,*Annotation*
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Vendor framework classes referenced by name.
-dontwarn com.samsung.android.**
-dontwarn android.hardware.display.**
-dontwarn android.os.ServiceManager
