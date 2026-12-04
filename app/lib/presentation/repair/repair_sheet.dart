// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/repair.dart';
import '../../l10n/l10n.dart';
import '../../providers/health_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';

/// A kind this app version doesn't know shows with the engine's label.
Future<void> showRepairSheet(
  BuildContext context,
  WidgetRef ref, {
  required RepairTarget target,
  required String title,
}) async {
  final repairs = ref.read(repairsProvider.notifier);
  final ids = await showSheet<Set<String>>(
    context,
    builder: (_) => _RepairSheet(offers: repairs.offers(target), title: title),
  );
  if (ids == null || ids.isEmpty) return;
  final touched = await repairs.run(target, ids);
  if (context.mounted) {
    showToast(context, touched > 0 ? context.l10n.repairStarted : context.l10n.repairNothingNeeded);
  }
}

class _RepairSheet extends StatefulWidget {
  const _RepairSheet({required this.offers, required this.title});

  final Future<List<RepairOffer>> offers;
  final String title;

  @override
  State<_RepairSheet> createState() => _RepairSheetState();
}

class _RepairSheetState extends State<_RepairSheet> {
  Set<String>? _chosen;

  @override
  Widget build(BuildContext context) => FutureBuilder(
    future: widget.offers,
    builder: (context, snapshot) {
      final offers = snapshot.data;
      final l10n = context.l10n;
      if (snapshot.hasError) return StateView.error(title: l10n.repairCheckFailed);
      if (offers == null) return const SizedBox(height: 160, child: StateView.loading());
      if (offers.isEmpty) return StateView.empty(icon: Icons.check_circle_outline, title: l10n.repairNothing);
      final chosen = _chosen ??= {
        for (final o in offers)
          if (o.recommended) o.id,
      };
      return Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
            child: Text(widget.title, style: Theme.of(context).textTheme.titleMedium),
          ),
          for (final o in offers)
            CheckboxListTile(
              value: chosen.contains(o.id),
              onChanged: (on) => setState(() => on! ? chosen.add(o.id) : chosen.remove(o.id)),
              title: Text(o.kind == RepairKind.other ? o.label : l10n.repairName(o.kind.name)),
              subtitle: Text(_repairCost(l10n, o)),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
            child: AppButton(
              onPressed: chosen.isEmpty ? null : () => Navigator.pop(context, chosen),
              label: l10n.repairRun,
            ),
          ),
        ],
      );
    },
  );
}

String _repairCost(AppLocalizations l10n, RepairOffer o) {
  final files = l10n.repairFiles(o.files);
  if (o.freedBytes > 0) {
    final freed = formatBytes(l10n, o.freedBytes);
    return o.comesBackBytes > 0
        ? l10n.repairFreesComesBack(freed, files, formatBytes(l10n, o.comesBackBytes))
        : l10n.repairFrees(freed, files);
  }
  if (o.downloadBytes > 0) return l10n.repairDownload(formatBytes(l10n, o.downloadBytes));
  return l10n.repairFree(files);
}
