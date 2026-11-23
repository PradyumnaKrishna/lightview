// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/spinner.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../ask_mobile_data.dart';
import '../common_text.dart';
import '../settings/settings_text.dart';

/// How the library's reading of Drive goes, in one row from the status stream: a small
/// state icon, the state and the last check, **Check now**, and **Activity**. The state
/// reads in the danger colour when the user must act (signed out, storage low).
class FolderReadingHeader extends ConsumerWidget {
  const FolderReadingHeader({super.key, required this.status});

  final LibraryStatus status;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final checking = status.state == SyncState.checking;
    final busy = checking || status.state == SyncState.readingDetails || status.state == SyncState.downloadingPreviews;
    // Paused or waiting is how the user set it; signed out or short of space needs them.
    final mustAct = status.state == SyncState.signedOut || status.state == SyncState.storageLow;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.xs, Space.s),
      child: Row(
        spacing: Space.s,
        children: [
          Icon(
            switch (status.state) {
              SyncState.upToDate => Icons.cloud_done_outlined,
              SyncState.paused || SyncState.waiting => Icons.pause_circle_outline,
              SyncState.signedOut => Icons.cloud_off_outlined,
              SyncState.storageLow => Icons.sd_card_alert_outlined,
              SyncState.checking => Icons.sync,
              SyncState.readingDetails || SyncState.downloadingPreviews => Icons.downloading,
            },
            size: IconSizes.regular,
            color: mustAct ? palette.danger : palette.accent,
          ),
          Expanded(
            child: Text.rich(
              TextSpan(
                children: [
                  TextSpan(text: syncStateText(status), style: mustAct ? context.textStyles.danger : null),
                  TextSpan(text: ' · ${_checked(status.lastCheck)}', style: context.textStyles.muted),
                ],
              ),
            ),
          ),
          AppButton(
            emphasis: ButtonEmphasis.plain,
            onPressed: checking
                ? null
                : () async {
                    final onMobileData = await askMobileData(context, ref, NowAction.check);
                    if (onMobileData == null || !context.mounted) return;
                    if (await ref.read(sourcesClientProvider).checkNow(onMobileData: onMobileData) is Failed &&
                        context.mounted) {
                      showToast(context, notNow, kind: ToastKind.error);
                    }
                  },
            label: checking ? 'Checking…' : 'Check now',
          ),
          IconButton(
            tooltip: 'Activity',
            onPressed: () => context.push(Routes.activity),
            icon: busy ? const Spinner() : const Icon(Icons.timeline),
          ),
        ],
      ),
    );
  }

  /// "checked 09:12" today, else "checked 3 Nov" (with the year when not this one).
  static String _checked(DateTime? at) {
    if (at == null) return 'not checked yet';
    final now = DateTime.now();
    if (at.year == now.year && at.month == now.month && at.day == now.day) {
      return 'checked ${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';
    }
    return 'checked ${formatDay(at, year: at.year != now.year)}';
  }
}
