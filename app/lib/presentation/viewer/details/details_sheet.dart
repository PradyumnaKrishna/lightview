// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../domain/models/item_details.dart';
import '../../../domain/models/people.dart';
import '../../../providers/engine_providers.dart';
import '../../../providers/people_providers.dart';
import '../../../routing/routes.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/state_view.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../common_text.dart';
import '../../people/person_face.dart';
import '../../timeline/timeline_text.dart';

/// Shows everything known about item [id] in a sheet the user drags from 60% to 95% of
/// the screen. Read from the phone alone.
Future<void> showItemDetails(BuildContext context, String id) => showModalBottomSheet<void>(
  context: context,
  isScrollControlled: true,
  showDragHandle: true,
  useSafeArea: true,
  backgroundColor: context.palette.surface,
  builder: (_) => DraggableScrollableSheet(
    expand: false,
    initialChildSize: 0.6,
    minChildSize: 0.6,
    maxChildSize: 0.95,
    builder: (context, scroll) => _DetailsBody(id: id, scroll: scroll),
  ),
);

class _DetailsBody extends ConsumerWidget {
  const _DetailsBody({required this.id, required this.scroll});

  final String id;
  final ScrollController scroll;

  @override
  Widget build(BuildContext context, WidgetRef ref) => switch (ref.watch(itemDetailsProvider(id))) {
    // Who is in it comes right under its name.
    AsyncData(value: final details?) => ListView(
      controller: scroll,
      children: _rows(context, details)..insert(1, _People(itemId: id)),
    ),
    AsyncData() => const StateView.empty(
      icon: Icons.hide_image_outlined,
      title: 'This file is no longer in the library',
    ),
    AsyncError() => StateView.error(
      title: loadFailed,
      action: AppButton(
        emphasis: ButtonEmphasis.plain,
        onPressed: () => ref.invalidate(itemDetailsProvider(id)),
        label: tryAgain,
      ),
    ),
    _ => const StateView.loading(),
  };

  /// Each row only when known.
  static List<Widget> _rows(BuildContext context, ItemDetails d) {
    final text = Theme.of(context).textTheme;
    final taken = d.takenAt;
    final exposure = _exposure(d);
    final place = d.place;
    return [
      Padding(
        padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
        child: SelectableText(d.name, style: text.titleMedium),
      ),
      _Row(
        icon: Icons.event,
        title: 'Taken',
        value: [
          '${dayTitle(taken, thisYear: DateTime.now().year)} · ${formatTime(taken)}',
          [
            if (d.utcOffset case final offset?) _utcOffset(offset) else 'Time zone unknown',
            if (d.dateFromFile) 'no date in the file; using the file\'s date',
          ].join(' · '),
        ].join('\n'),
      ),
      if ((d.width, d.height) case (final w?, final h?))
        _Row(icon: Icons.aspect_ratio, title: 'Size', value: '$w × $h${d.rotated ? ' (rotated)' : ''}'),
      if (d.duration case final duration?)
        _Row(icon: Icons.timer_outlined, title: 'Duration', value: formatLength(duration)),
      if (d.camera != null || d.lens != null)
        _Row(icon: Icons.photo_camera_outlined, title: d.camera ?? 'Camera', value: d.lens),
      if (exposure.isNotEmpty) _Row(icon: Icons.exposure, title: 'Exposure', value: exposure),
      if (place != null || d.latitude != null)
        _Row(
          icon: Icons.place_outlined,
          title: place == null ? 'Location' : _place(place),
          value: switch ((d.latitude, d.longitude)) {
            (final lat?, final lon?) => '${lat.toStringAsFixed(5)}, ${lon.toStringAsFixed(5)}',
            _ => null,
          },
        ),
      if (d.description case final description?) _Row(icon: Icons.notes, title: 'Description', value: description),
      if (d.rating case final rating? when rating > 0)
        _Row(icon: Icons.star_outline, title: 'Rating', value: '★' * rating),
      if (d.isMotionPhoto) const _Row(icon: Icons.motion_photos_on_outlined, title: 'Motion photo'),
      if (d.isLivePhoto) const _Row(icon: Icons.motion_photos_auto_outlined, title: 'Live Photo'),
      if (d.burstId case final burst?) _Row(icon: Icons.burst_mode_outlined, title: 'Burst', value: burst),
      _Row(
        icon: Icons.insert_drive_file_outlined,
        title: 'File',
        value:
            '${d.folderPath.isEmpty ? '' : '${d.folderPath}/'}${d.name}\n'
            '${formatBytes(d.sizeBytes)}${d.mimeType == null ? '' : ' · ${d.mimeType}'}',
      ),
      if (d.unreadable case final cause?)
        _Row(
          icon: Icons.warning_amber,
          title: 'Details could not be read',
          value: switch (cause) {
            UnreadableCause.headersTooLarge => 'Its headers are larger than Light View reads',
            UnreadableCause.unknownFormat => 'Light View doesn\'t know this file\'s format',
            UnreadableCause.damaged => 'The file looks damaged',
          },
        ),
    ];
  }
}

/// The faces in the item, once People is on and found any: each round, with the name or
/// no caption; a person's face opens them, and Edit faces the boxes over the photo.
/// Hidden people's faces don't show. Opening either closes the sheet first.
class _People extends ConsumerWidget {
  const _People({required this.itemId});

  final String itemId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    if (ref.watch(peopleOnProvider) != true) return const SizedBox.shrink();
    final faces = [
      for (final f in ref.watch(facesInProvider(itemId)).value ?? const <FaceInItem>[])
        if (!f.personHidden) f,
    ];
    if (faces.isEmpty) return const SizedBox.shrink();
    final router = GoRouter.of(context);
    void open(String location) {
      Navigator.pop(context);
      router.push(location);
    }

    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.s, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text('PEOPLE', style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted)),
              ),
              TextButton(onPressed: () => open(Routes.editFaces(itemId)), child: const Text('Edit faces')),
            ],
          ),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: Space.l,
              children: [
                for (final f in faces)
                  FaceWithCaption(
                    face: f.face,
                    size: 56,
                    caption: f.name,
                    onTap: switch (f.personId) {
                      final person? => () => open(Routes.person(person)),
                      // No one yet: who it is is set in Edit faces.
                      null => () => open(Routes.editFaces(itemId)),
                    },
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// One fact: an icon, what it is, and its value, which can be selected and copied.
class _Row extends StatelessWidget {
  const _Row({required this.icon, required this.title, this.value});

  final IconData icon;
  final String title;
  final String? value;

  @override
  Widget build(BuildContext context) {
    final value = this.value;
    return ListTile(leading: Icon(icon), title: Text(title), subtitle: value == null ? null : SelectableText(value));
  }
}

/// "UTC+05:30".
String _utcOffset(Duration offset) {
  final minutes = offset.inMinutes.abs();
  final sign = offset.isNegative ? '-' : '+';
  return 'UTC$sign${(minutes ~/ 60).toString().padLeft(2, '0')}:${(minutes % 60).toString().padLeft(2, '0')}';
}

/// "f/1.8 · 1/120 s · ISO 50 · 26 mm", from what is known; empty when nothing is.
String _exposure(ItemDetails d) => [
  if (d.fNumber case final f?) 'f/${f.toStringAsFixed(1)}',
  if (d.exposureTime case final t?) '$t s',
  if (d.iso case final iso?) 'ISO $iso',
  if (d.focalLength case final mm?) '${mm.toStringAsFixed(mm % 1 == 0 ? 0 : 1)} mm',
].join(' · ');

/// "Panaji, Goa, India".
String _place(Place p) => [p.city, p.region, p.country].whereType<String>().join(', ');
