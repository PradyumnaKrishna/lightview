# WorkManager stores a worker's class name with its queued work, and EngineWorkerFactory
# matches on it; a name changed by shrinking in a later build would orphan queued work.
-keep class in.onpy.lightview.engine.android.work.IndexWorker { <init>(...); }
-keep class in.onpy.lightview.engine.android.work.PreviewWorker { <init>(...); }
-keep class in.onpy.lightview.engine.android.work.ResumeWorker { <init>(...); }

# metadata-extractor creates its directory classes reflectively
# (Metadata.getOrCreateDirectory → Class.newInstance), so their constructors look
# unused to R8. Without this, release builds report most files as unreadable.
-keep class com.drew.metadata.** { *; }

# The rclone bridge's native code finds gomobile's support classes and the generated
# bindings by name through JNI; shrunk or renamed, the app aborts on the first call
# ("failed to find method Seq.getRef").
-keep class go.** { *; }
-keep class in.onpy.lightview.rcbridge.** { *; }
