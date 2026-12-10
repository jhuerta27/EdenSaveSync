# Shizuku UserService & AIDL contract instantiated via reflection in the Shizuku process
-keep class com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileService { *; }
-keep interface com.jotasoft.edensavesync.data.storage.shizuku.IShizukuFileService { *; }
-keep class com.jotasoft.edensavesync.data.storage.shizuku.IShizukuFileService$** { *; }
-keep class rikka.shizuku.** { *; }
