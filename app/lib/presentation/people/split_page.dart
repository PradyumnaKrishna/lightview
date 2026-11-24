// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_face.dart';
import 'person_picker.dart';

/// Split: person [id]'s faces in the parts grouping holds together,
/// largest first, each a row of faces with its photo count, and "Came with a merge" on a
/// part that mostly did, so a wrong merge shows. A tap chooses a whole part;
/// Open shows a part's faces to choose single ones. Who is it? asks the picker, then moves
/// everything chosen at once: theirs for good, this person's no longer. How a wrong merge
/// is taken apart. Pops the person's ID (new when a group became a person).
class SplitPage extends ConsumerStatefulWidget {
  const SplitPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<SplitPage> createState() => _SplitPageState();
}

class _SplitPageState extends ConsumerState<SplitPage> {
  late String _id = widget.id;
  late Future<List<Part>> _parts = ref.read(peopleClientProvider).parts(_id);

  /// The keys of the faces chosen, across parts.
  final _chosen = <String>{};

  /// The part opened to choose single faces, an index into the parts.
  int? _open;
  bool _moving = false;

  @override
  Widget build(BuildContext context) {
    final name = ref.watch(peopleProvider.select((v) => v.value?.where((p) => p.id == _id).firstOrNull?.name));
    return PopScope(
      // Back closes an opened part first.
      canPop: _open == null,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) setState(() => _open = null);
      },
      child: FutureBuilder(
        future: _parts,
        builder: (context, snapshot) {
          final parts = snapshot.data ?? const <Part>[];
          final open = _open;
          final chosen = [
            for (final part in parts)
              for (final f in part.faces)
                if (_chosen.contains(f.key)) f,
          ];
          return Scaffold(
            appBar: AppBar(
              leading: open == null
                  ? CloseButton(onPressed: () => context.pop(_id))
                  : BackButton(onPressed: () => setState(() => _open = null)),
              title: Text(name == null ? 'Split' : 'Split $name'),
            ),
            body: switch (snapshot) {
              AsyncSnapshot(:final data?) when data.isEmpty => const StateView.empty(
                icon: Icons.face_outlined,
                title: 'No faces to split',
              ),
              AsyncSnapshot(hasData: true) when open != null => _faces(parts[open].faces),
              AsyncSnapshot(hasData: true) => _list(context, parts),
              AsyncSnapshot(hasError: true) => StateView.error(
                title: loadFailed,
                action: AppButton(onPressed: _reload, label: tryAgain),
              ),
              _ => const StateView.loading(),
            },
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
          );
        },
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
                  LayoutBuilder(
                    builder: (context, box) {
                      const size = 48.0;
                      final fit = ((box.maxWidth + Space.s) / (size + Space.s)).floor();
                      return Row(
                        spacing: Space.s,
                        children: [for (final f in part.take(fit)) PersonFace(face: f, size: size)],
                      );
                    },
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    },
  );

  /// An opened part: its faces four across, each chosen on its own.
  Widget _faces(List<Face> part) => LayoutBuilder(
    builder: (context, box) {
      const columns = 4;
      final size = (box.maxWidth - 2 * Space.l - (columns - 1) * Space.m) / columns;
      return GridView.count(
        crossAxisCount: columns,
        mainAxisSpacing: Space.m,
        crossAxisSpacing: Space.m,
        padding: const EdgeInsets.all(Space.l),
        children: [
          for (final f in part)
            FaceWithCaption(
              face: f,
              size: size,
              caption: null,
              selected: _chosen.contains(f.key),
              onTap: () => setState(() => _chosen.contains(f.key) ? _chosen.remove(f.key) : _chosen.add(f.key)),
            ),
        ],
      );
    },
  );

  /// Asks who [faces] are, then makes them that person's and not this one's.
  Future<void> _move(List<Face> faces) async {
    final pick = await pickPerson(context, face: faces.first, title: 'Who is it?', exclude: {_id});
    if (pick == null || !mounted) return;
    setState(() => _moving = true);
    // Where they went is said by moveFaces, which also says when it failed.
    final moved = await moveFaces(context, ref, faces, pick);
    final left = moved is PersonDone ? await ref.read(peopleClientProvider).decide(_id, faces, confirmed: false) : null;
    if (!mounted) return;
    setState(() => _moving = false);
    switch (left) {
      case null:
        return;
      case PersonDone(:final id):
        _id = id;
        _reload();
      // Nothing of them is left here, or regrouping took them meanwhile.
      case PersonNotFound() || PersonBadName():
        context.pop();
    }
  }

  void _reload() => setState(() {
    _chosen.clear();
    _open = null;
    _parts = ref.read(peopleClientProvider).parts(_id);
  });
}
