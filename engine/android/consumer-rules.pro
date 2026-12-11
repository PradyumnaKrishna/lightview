# WorkManager stores a worker's class name with its queued work, and EngineWorkerFactory
# matches on it; a name changed by shrinking in a later build would orphan queued work.
-keep class in.onpy.lightview.engine.android.work.IndexWorker { <init>(...); }
-keep class in.onpy.lightview.engine.android.work.PreviewWorker { <init>(...); }
-keep class in.onpy.lightview.engine.android.work.ResumeWorker { <init>(...); }

# metadata-extractor creates directories reflectively (DirectoryTiffHandler.pushDirectory →
# Class.newInstance), so their no-argument constructors look unused to R8. Without this, release
# builds report most files as unreadable. It is the library's only reflection.
-keepclassmembers class * extends com.drew.metadata.Directory { <init>(); }

