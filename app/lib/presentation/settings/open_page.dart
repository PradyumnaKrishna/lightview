// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/toast.dart';

/// In the user's browser; says so when there is none.
Future<void> openPage(BuildContext context, WidgetRef ref, String url) async {
  final opened = await ref.read(deviceClientProvider).openWebPage(url);
  if (!opened && context.mounted) showToast(context, context.l10n.commonNoBrowser, kind: ToastKind.error);
}
