// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../format.dart';
import 'state_view.dart';

/// A page body that waits for every one of [values]: loading until all have data, an
/// error with the engine's reason and [retryLabel] when any failed, then [builder]. Pages read the values with
/// `requireValue` inside it.
class AsyncBody extends StatelessWidget {
  const AsyncBody({
    super.key,
    required this.values,
    required this.errorTitle,
    required this.retryLabel,
    required this.onRetry,
    required this.builder,
  });

  final List<AsyncValue<Object?>> values;
  final String errorTitle;
  final String retryLabel;
  final VoidCallback onRetry;
  final WidgetBuilder builder;

  @override
  Widget build(BuildContext context) {
    if (values.where((v) => v.hasError && !v.hasValue).firstOrNull case final failed?) {
      return StateView.error(
        title: errorTitle,
        message: formatReason(failed.error!),
        action: FilledButton(onPressed: onRetry, child: Text(retryLabel)),
      );
    }
    return values.every((v) => v.hasValue) ? builder(context) : const StateView.loading();
  }
}
