// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../l10n/l10n.dart';
import '../format.dart';
import 'app_button.dart';
import 'state_view.dart';

/// Pages read the values with `requireValue` inside [builder].
class AsyncBody extends StatelessWidget {
  const AsyncBody({super.key, required this.values, required this.onRetry, required this.builder});

  final List<AsyncValue<Object?>> values;
  final VoidCallback onRetry;
  final WidgetBuilder builder;

  @override
  Widget build(BuildContext context) {
    if (values.where((v) => v.hasError && !v.hasValue).firstOrNull case final failed?) {
      return StateView.error(
        title: context.l10n.commonLoadFailed,
        message: formatReason(failed.error!),
        action: AppButton(onPressed: onRetry, label: context.l10n.commonTryAgain),
      );
    }
    return values.every((v) => v.hasValue) ? builder(context) : const StateView.loading();
  }
}
