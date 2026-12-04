// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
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
import '../settings/settings_text.dart';

class FolderReadingHeader extends ConsumerWidget {
  const FolderReadingHeader({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(statusProvider).requireValue;
    final palette = context.palette;
    final l10n = context.l10n;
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
                  TextSpan(text: syncStateText(l10n, status), style: mustAct ? context.textStyles.danger : null),
                  TextSpan(text: ' · ${_checked(l10n, status.lastCheck)}', style: context.textStyles.muted),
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
                      showToast(context, l10n.commonNotNow, kind: ToastKind.error);
                    }
                  },
            label: checking ? l10n.foldersChecking : l10n.foldersCheckNow,
          ),
          IconButton(
            tooltip: l10n.activityTitle,
            onPressed: () => context.push(Routes.activity),
            icon: busy ? const Spinner() : const Icon(Icons.timeline),
          ),
        ],
      ),
    );
  }

  static String _checked(AppLocalizations l10n, DateTime? at) {
    if (at == null) return l10n.foldersNotChecked;
    final now = DateTime.now();
    if (at.year == now.year && at.month == now.month && at.day == now.day) {
      return l10n.foldersCheckedAt(formatTime(l10n, at));
    }
    return l10n.foldersCheckedAt(formatDay(l10n, at, year: at.year != now.year));
  }
}
