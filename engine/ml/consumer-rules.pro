# SPDX-License-Identifier: GPL-3.0-or-later
# ONNX Runtime's and LiteRT's native code find their Java classes and members by name.
-keep class ai.onnxruntime.** { *; }
# LiteRT's AI pack provider needs Play's delivery, which the build leaves out.
-keep class !com.google.ai.edge.litert.deployment.**,com.google.ai.edge.litert.** { *; }
