# SPDX-License-Identifier: GPL-3.0-or-later
# metadata-extractor creates directories reflectively (DirectoryTiffHandler.pushDirectory →
# Class.newInstance), so their no-argument constructors look unused to R8. Without this, release
# builds report most files as unreadable. It is the library's only reflection.
-keepclassmembers class * extends com.drew.metadata.Directory { <init>(); }

