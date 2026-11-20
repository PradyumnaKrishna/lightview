// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/repair.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';

Future<void> showRepairSheet(BuildContext context, {required RepairTarget target, required String title}) async {
  final healthClient = ProviderScope.containerOf(context).read(healthClientProvider);
  final ids = await showSheet<Set<String>>(
    context,
    builder: (_) => _RepairSheet(offers: healthClient.repairs(target), title: title),
  );
  if (ids == null || ids.isEmpty) return;
  final touched = await healthClient.repair(target, ids);
  if (context.mounted) showToast(context, touched > 0 ? 'Started; see Activity' : 'Nothing needed repairing');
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
      if (snapshot.hasError) return const StateView.error(title: 'Couldn\'t check what to repair');
      if (offers == null) return const SizedBox(height: 160, child: StateView.loading());
      if (offers.isEmpty) return const StateView.empty(icon: Icons.check_circle_outline, title: 'Nothing to repair');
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
              title: Text(_repairName(o)),
              subtitle: Text(_repairCost(o)),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
            child: AppButton(onPressed: chosen.isEmpty ? null : () => Navigator.pop(context, chosen), label: 'Run'),
          ),
        ],
      );
    },
  );
}

String _repairName(RepairOffer offer) => switch (offer.kind) {
  RepairKind.rederive => 'Read details and remake thumbnail',
  RepairKind.previewAgain => 'Download the preview again',
  RepairKind.extraPreviews => 'Previews outside your setting',
  RepairKind.other => offer.label,
};

/// "Free · 3 files", "About 4.1 MB to download", "Frees 96 MB · 310 MB downloads if they come back".
String _repairCost(RepairOffer o) {
  final files = '${o.files} file${o.files == 1 ? '' : 's'}';
  if (o.freedBytes > 0) {
    final back = o.comesBackBytes > 0 ? ' · ${formatBytes(o.comesBackBytes)} downloads if needed again' : '';
    return 'Frees ${formatBytes(o.freedBytes)} · $files$back';
  }
  if (o.downloadBytes > 0) return 'About ${formatBytes(o.downloadBytes)} to download, within today\'s data limit';
  return 'Free: nothing downloads · $files';
}
