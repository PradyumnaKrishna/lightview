// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'repair_strings.dart';

Future<void> showRepairSheet(BuildContext context, {required RepairTarget target, required String title}) async {
  final healthClient = ProviderScope.containerOf(context).read(healthClientProvider);
  final ids = await showSheet<Set<String>>(
    context,
    builder: (_) => _RepairSheet(offers: healthClient.repairs(target), title: title),
  );
  if (ids == null || ids.isEmpty) return;
  final outcome = await healthClient.repair(target, ids);
  if (!context.mounted) return;
  switch (outcome) {
    case Failed():
      showToast(context, CommonStrings.notNow, kind: ToastKind.error);
    case _:
      showToast(context, 'Started; see Activity');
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
      if (snapshot.hasError) return const StateView.error(title: 'Couldn\'t check what to repair');
      if (offers == null) return const SizedBox(height: 160, child: StateView.loading());
      if (offers.isEmpty) return const StateView.empty(icon: Icons.check_circle_outline, title: RepairStrings.nothing);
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
              title: Text(RepairStrings.name(o)),
              subtitle: Text(RepairStrings.cost(o)),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
            child: FilledButton(
              onPressed: chosen.isEmpty ? null : () => Navigator.pop(context, chosen),
              child: const Text('Run'),
            ),
          ),
        ],
      );
    },
  );
}
