// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';

class TimelineMoving extends InheritedNotifier<ValueNotifier<bool>> {
  const TimelineMoving({super.key, required ValueNotifier<bool> super.notifier, required super.child});

  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<TimelineMoving>()?.notifier?.value ?? false;
}
