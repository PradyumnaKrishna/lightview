// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/search_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'search_filters.dart';

/// Any number of cameras, by their makers; [current] are the filters in force. With [among], only those it holds: the
/// namesakes some words name.
Future<Picked?> pickCameras(BuildContext context, {required Set<SearchFilter> current, Set<SearchFilter>? among}) =>
    showSheet<Picked>(
      context,
      title: context.l10n.searchCamera,
      tall: true,
      builder: (context) => Consumer(
        builder: (context, ref, _) => switch (ref.watch(cameraMakersProvider)) {
          AsyncValue(value: final all?) => switch (_among(all, among)) {
            final makers when makers.isEmpty => const NothingToChoose(),
            final makers => _Cameras(makers: makers, current: current),
          },
          AsyncError() => const NothingToChoose(),
          _ => const StateView.loading(),
        },
      ),
    );

List<CameraMaker> _among(List<CameraMaker> all, Set<SearchFilter>? among) => among == null
    ? all
    : [
        for (final maker in all)
          if ([
                for (final c in maker.cameras)
                  if (c.names.any((n) => among.contains(CameraFilter(n)))) c,
              ]
              case final cameras when cameras.isNotEmpty)
            (name: maker.name, cameras: cameras),
      ];

/// Makers beside the models of the one open. Each side scrolls on its own, so both are kept from moving the sheet, and
/// what doesn't fit shows: a scroll bar while there is more, and a height that cuts a row in half.
class _Cameras extends StatefulWidget {
  const _Cameras({required this.makers, required this.current});

  final List<CameraMaker> makers;
  final Set<SearchFilter> current;

  @override
  State<_Cameras> createState() => _CamerasState();
}

class _CamerasState extends State<_Cameras> {
  late final _chosen = {
    for (final maker in widget.makers)
      for (final c in maker.cameras)
        for (final name in c.names)
          if (widget.current.contains(CameraFilter(name))) name,
  };

  late int _open = max(0, widget.makers.indexWhere(_someChosen));

  late final _makers = ScrollController(initialScrollOffset: max(0, _open - 1) * _rowHeight(context));
  final _models = ScrollController();

  /// A one-line [ListRow]'s, which the makers take too.
  static double _rowHeight(BuildContext context) =>
      max(56, MediaQuery.textScalerOf(context).scale(16) * 1.5 + 2 * Space.s);

  @override
  void dispose() {
    _makers.dispose();
    _models.dispose();
    super.dispose();
  }

  bool _isChosen(({String model, List<String> names}) camera) => camera.names.any(_chosen.contains);

  bool _someChosen(CameraMaker maker) => maker.cameras.any(_isChosen);

  void _choose(Iterable<({String model, List<String> names})> cameras, {required bool on}) => setState(() {
    final names = cameras.expand((c) => c.names);
    on ? _chosen.addAll(names) : _chosen.removeAll(names);
  });

  void _show(int maker) {
    setState(() => _open = maker);
    if (_models.hasClients) _models.jumpTo(0);
  }

  double _height(BuildContext context) {
    final row = _rowHeight(context);
    final most = widget.makers
        .map((m) => m.cameras.length + (m.cameras.length > 1 ? 1 : 0))
        .fold(widget.makers.length, max);
    final fits = (MediaQuery.sizeOf(context).height * 0.5 / row).floor();
    return most <= fits ? most * row : (max(2, fits) - 0.5) * row;
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final open = widget.makers[_open];
    final all = open.cameras.every(_isChosen);
    return Column(
      mainAxisSize: MainAxisSize.min,
      spacing: Space.m,
      children: [
        Flexible(
          child: SizedBox(
            height: _height(context),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                spacing: Space.s,
                children: [
                  Expanded(
                    flex: 2,
                    child: _Side(
                      controller: _makers,
                      children: [
                        for (final (i, maker) in widget.makers.indexed)
                          _Maker(
                            name: maker.name ?? l10n.searchCameraOther,
                            open: i == _open,
                            someChosen: _someChosen(maker),
                            onTap: () => _show(i),
                          ),
                      ],
                    ),
                  ),
                  Expanded(
                    flex: 3,
                    child: Material(
                      color: context.palette.background,
                      borderRadius: BorderRadius.circular(Radii.l),
                      clipBehavior: Clip.antiAlias,
                      child: _Side(
                        controller: _models,
                        children: [
                          if (open.cameras.length > 1)
                            ListRow.checkbox(
                              title: l10n.searchCameraAll,
                              checked: all,
                              onTap: () => _choose(open.cameras, on: !all),
                            ),
                          for (final c in open.cameras)
                            ListRow.checkbox(
                              title: c.model,
                              checked: _isChosen(c),
                              onTap: () => _choose([c], on: !_isChosen(c)),
                            ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
        ClearRow(onApply: () => Navigator.pop(context, _picked())),
      ],
    );
  }

  Picked _picked() => _chosen.isEmpty
      ? const Cleared()
      : Chosen([
          for (final maker in widget.makers)
            for (final c in maker.cameras)
              for (final name in c.names)
                if (_chosen.contains(name)) (value: CameraFilter(name), label: c.model),
        ]);
}

class _Side extends StatelessWidget {
  const _Side({required this.controller, required this.children});

  final ScrollController controller;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) => Scrollbar(
    controller: controller,
    thumbVisibility: true,
    child: ListView(controller: controller, padding: EdgeInsets.zero, children: children),
  );
}

class _Maker extends StatelessWidget {
  const _Maker({required this.name, required this.open, required this.someChosen, required this.onTap});

  final String name;
  final bool open;
  final bool someChosen;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Semantics(
      button: true,
      selected: open,
      label: someChosen ? context.l10n.searchCameraSomeChosen(name) : name,
      excludeSemantics: true,
      onTap: onTap,
      child: Material(
        color: open ? palette.background : Colors.transparent,
        borderRadius: BorderRadius.circular(Radii.m),
        child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(Radii.m),
          child: ConstrainedBox(
            constraints: BoxConstraints(minHeight: _CamerasState._rowHeight(context)),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.m),
              child: Row(
                spacing: Space.s,
                children: [
                  Expanded(
                    child: Text(
                      name,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.bodyLarge,
                    ),
                  ),
                  if (someChosen) Icon(Icons.circle, size: Space.s, color: palette.accent),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
