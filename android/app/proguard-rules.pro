# Run by app_process from the APK as the shell user (SimControl): its main is called by name.
-keep class com.efira.app.modem.SimHelper { public static void main(java.lang.String[]); }
