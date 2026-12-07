# SPDX-License-Identifier: GPL-3.0-or-later
# ONNX Runtime's and LiteRT's native code find their Java classes and members by name.
-keep class ai.onnxruntime.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
