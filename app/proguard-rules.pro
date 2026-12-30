# Keep Billing Library & ModeGuard components for release R8 builds
-keep class com.android.billingclient.api.** { *; }
-keep class com.modeguard.aod.ModeGuardApplication { *; }
-keep class com.modeguard.aod.widget.ModeGuardWidgetProvider { *; }
-keep class com.modeguard.aod.service.CallMonitorReceiver { *; }
-keep class com.modeguard.aod.service.VipAlertStopReceiver { *; }
-keep class com.modeguard.aod.service.BootReceiver { *; }
-keep class com.modeguard.aod.service.ScreenMonitorService { *; }
-keep class com.modeguard.aod.service.SyncWorker { *; }
-keep class com.modeguard.aod.ui.AodModeOverlayActivity { *; }
-keep class com.modeguard.aod.data.** { *; }

# Keep libphonenumber metadata & classes
-keep class com.google.i18n.phonenumbers.** { *; }

# Keep Firebase Crashlytics line numbers & source attributes for deobfuscation
-keepattributes SourceFile,LineNumberTable
-keep public class * extends java.lang.Exception

# Keep WorkManager workers invoked via reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Silence benign warnings from optional security-crypto / Tink references
-dontwarn com.google.crypto.tink.**
-dontwarn java.lang.management.**
