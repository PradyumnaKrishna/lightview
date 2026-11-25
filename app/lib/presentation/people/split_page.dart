// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Split: person [id]'s parts, whole or face by face, moved to whoever
/// the picker names.
class SplitPage extends ConsumerStatefulWidget {
  const SplitPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<SplitPage> createState() => _SplitPageState();
}

class _SplitPageState extends ConsumerState<SplitPage> {
  String get _id => ref.read(personMovesProvider)[widget.id] ?? widget.id;

  /// The keys of the faces chosen, across parts.
  final _chosen = <String>{};

  /// The part opened to choose single faces, an index into the parts.
  int? _open;
  bool _moving = false;

  @override
  Widget build(BuildContext context) {
    final name = ref.watch(personProvider(widget.id).select((p) => p?.name));
    final id = ref.watch(personMovesProvider.select((m) => m[widget.id])) ?? widget.id;
    final parts = ref.watch(partsProvider(id));
    final open = _open;
    final chosen = [
      for (final part in parts.value ?? const <Part>[])
        for (final f in part.faces)
          if (_chosen.contains(f.key)) f,
    ];
    return PopScope(
      // Back closes an opened part first.
      canPop: open == null,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) setState(() => _open = null);
      },
      child: Scaffold(
        appBar: AppBar(
          leading: open == null ? const CloseButton() : BackButton(onPressed: () => setState(() => _open = null)),
          title: Text(name == null ? 'Split' : 'Split $name'),
        ),
        body: AsyncBody(
          values: [parts],
          errorTitle: loadFailed,
          retryLabel: tryAgain,
          onRetry: () => ref.invalidate(partsProvider(id)),
          builder: (context) => switch (parts.requireValue) {
            final parts when parts.isEmpty => const StateView.empty(
              icon: Icons.face_outlined,
              title: 'No faces to split',
            ),
            final parts when open != null && open < parts.length => _faces(parts[open].faces),
            final parts => _list(context, parts),
          },
        ),
        bottomNavigationBar: chosen.isEmpty
            ? null
            : SafeArea(
                child: Padding(
                  padding: const EdgeInsets.all(Space.l),
                  child: AppButton(
                    onPressed: _moving ? null : () => _move(chosen),
                    label: 'Who is it? · ${photosText({for (final f in chosen) f.itemId}.length)}',
                  ),
                ),
              ),
      ),
    );
  }

  Widget _list(BuildContext context, List<Part> parts) => ListView.separated(
    padding: const EdgeInsets.all(Space.l),
    itemCount: parts.length,
    separatorBuilder: (_, _) => const SizedBox(height: Space.m),
    itemBuilder: (context, i) {
      final part = parts[i].faces;
      final chosen = part.where((f) => _chosen.contains(f.key)).length;
      final whole = chosen == part.length;
      final palette = context.palette;
      return Material(
        color: palette.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(Radii.m),
          side: whole ? BorderSide(color: palette.accent, width: 2) : BorderSide.none,
        ),
        clipBehavior: Clip.antiAlias,
        child: InkWell(
          onTap: () => setState(() {
            final keys = [for (final f in part) f.key];
            whole ? _chosen.removeAll(keys) : _chosen.addAll(keys);
          }),
          child: Semantics(
            selected: whole,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(Space.m, Space.xs, Space.xs, Space.m),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              chosen == 0 || whole
                                  ? photosText({for (final f in part) f.itemId}.length)
                                  : '${photosText({for (final f in part) f.itemId}.length)} · $chosen chosen',
                            ),
                            if (parts[i].merged) Text('Came with a merge', style: context.textStyles.muted),
                          ],
                        ),
                      ),
                      if (whole) Icon(Icons.check_circle, color: palette.accent, size: IconSizes.small),
                      TextButton(onPressed: () => setState(() => _open = i), child: const Text('Open')),
                    ],
                  ),
                  FaceStrip(items: part, face: (f) => f, size: 48),
                ],
              ),
            ),
          ),
        ),
      );
    },
  );

  /// An opened part: its faces, each chosen on its own.
  Widget _faces(List<Face> part) => CustomScrollView(
    slivers: [
      FaceGrid(
        items: part,
        face: (f) => f,
        columns: 4,
        mark: (f) => _chosen.contains(f.key) ? FaceMark.picked : FaceMark.none,
        onTap: (f) => setState(() => _chosen.contains(f.key) ? _chosen.remove(f.key) : _chosen.add(f.key)),
      ),
    ],
  );

  /// Asks who [faces] are, then makes them that person's and not this one's.
  Future<void> _move(List<Face> faces) async {
    final asked = _id;
    final pick = await pickPerson(context, face: faces.first, title: 'Who is it?', exclude: {asked});
    if (pick == null || !mounted) return;
    setState(() => _moving = true);
    // Where they went is said by moveFaces, which also says when it failed.
    final moved = await moveFaces(context, faces, pick);
    final left = moved is PersonDone && mounted
        ? await ref.read(peopleClientProvider).decide(asked, faces, confirmed: false)
        : null;
    if (!mounted) return;
    setState(() => _moving = false);
    switch (left) {
      case null:
        return;
      // The parts follow the change by themselves.
      case PersonDone():
        ref.read(personMovesProvider.notifier).record(asked, left);
        setState(() {
          _chosen.clear();
          _open = null;
        });
      // Nothing of them is left here, or regrouping took them meanwhile.
      case PersonNotFound() || PersonBadName():
        context.pop();
    }
  }
}
