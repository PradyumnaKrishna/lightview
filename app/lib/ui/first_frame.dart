// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/widgets.dart';

/// Keeps Android's launch window up until the first screen has its content (the timeline's
/// first thumbnails, or a page with nothing to load), as other galleries open straight onto
/// their grid; at most [_longest], so a slow start still shows the app.
void holdFirstFrame() {
  WidgetsBinding.instance.deferFirstFrame();
  _held = Timer(_longest, showFirstFrame);
  _shown = Completer();
}

void showFirstFrame() {
  final held = _held;
  if (held == null) return;
  _held = null;
  held.cancel();
  WidgetsBinding.instance.allowFirstFrame();
  _shown?.complete();
  _shown = null;
}

/// Work the first screen doesn't need waits for this, so as not to slow it.
Future<void> get firstFrameShown => _shown?.future ?? Future.value();

Timer? _held;
Completer<void>? _shown;
const _longest = Duration(milliseconds: 700);
