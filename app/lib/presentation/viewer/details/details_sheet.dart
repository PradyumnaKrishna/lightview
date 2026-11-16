// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/item_details.dart';
import '../../../providers/engine_providers.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/state_view.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../common_strings.dart';
import '../../timeline/timeline_strings.dart';
import '../viewer_strings.dart';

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
    AsyncData(value: final details?) => ListView(controller: scroll, children: _rows(context, details)),
    AsyncData() => const StateView.empty(
      icon: Icons.hide_image_outlined,
      title: 'This file is no longer in the library',
    ),
    AsyncError() => StateView.error(
      title: CommonStrings.loadFailed,
      action: AppButton(
        emphasis: ButtonEmphasis.plain,
        onPressed: () => ref.invalidate(itemDetailsProvider(id)),
        label: CommonStrings.tryAgain,
      ),
    ),
    _ => const StateView.loading(),
  };

  /// Each row only when known.
  static List<Widget> _rows(BuildContext context, ItemDetails d) {
    final text = Theme.of(context).textTheme;
    final taken = d.takenAt;
    final exposure = ViewerStrings.exposure(d);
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
          '${TimelineStrings.day(taken, thisYear: DateTime.now().year)} · ${ViewerStrings.time(taken)}',
          [
            if (d.utcOffset case final offset?) ViewerStrings.utcOffset(offset) else 'Time zone unknown',
            if (d.dateFromFile) 'no date in the file; using the file\'s date',
          ].join(' · '),
        ].join('\n'),
      ),
      if ((d.width, d.height) case (final w?, final h?))
        _Row(
          icon: Icons.aspect_ratio,
          title: 'Size',
          value: '${ViewerStrings.dimensions(w, h)}${d.rotated ? ' (rotated)' : ''}',
        ),
      if (d.duration case final duration?)
        _Row(icon: Icons.timer_outlined, title: 'Duration', value: ViewerStrings.length(duration)),
      if (d.camera != null || d.lens != null)
        _Row(icon: Icons.photo_camera_outlined, title: d.camera ?? 'Camera', value: d.lens),
      if (exposure.isNotEmpty) _Row(icon: Icons.exposure, title: 'Exposure', value: exposure),
      if (place != null || d.latitude != null)
        _Row(
          icon: Icons.place_outlined,
          title: place == null ? 'Location' : ViewerStrings.place(place),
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
