// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/item_details.dart';
import '../../../domain/models/people.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/state_view.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../common_text.dart';
import '../../timeline/timeline_text.dart';
import 'details_people.dart';
import 'faces_sheet.dart';

/// The viewer's sheet under the photo, which fits above it:
/// everything known about item [id], or with [faces] the Faces sheet over its faces. It is part
/// of the viewer rather than a route over it, so the photo above stays tappable. Dragging takes
/// it from its rest ([rest], or [facesRest] with [faces]) up to [tallest] of the viewer, or down
/// to close it; [onExtent] is told how much of the viewer it covers as it moves (0 to 1). A
/// face tapped, or "+N" (null), goes to [onFace]; Done on the Faces sheet to [onDone].
class DetailsPanel extends StatelessWidget {
  const DetailsPanel({
    super.key,
    required this.id,
    required this.controller,
    required this.onExtent,
    required this.faces,
    required this.onFace,
    required this.onDone,
    this.initialExtent = 0,
  });

  final String id;
  final DraggableScrollableController controller;
  final ValueChanged<double> onExtent;
  final bool faces;
  final ValueChanged<FaceInItem?> onFace;
  final VoidCallback onDone;

  /// How much of the viewer it covers as it is built: 0 when it is to slide up, its rest when it is built again while up.
  final double initialExtent;

  static const rest = 0.42;
  static const facesRest = 0.6;
  static const tallest = 0.95;

  @override
  Widget build(BuildContext context) => NotificationListener<DraggableScrollableNotification>(
    onNotification: (notification) {
      onExtent(notification.extent);
      return true;
    },
    child: DraggableScrollableSheet(
      controller: controller,
      initialChildSize: initialExtent,
      minChildSize: 0,
      maxChildSize: tallest,
      snap: true,
      snapSizes: [if (faces) facesRest else rest],
      builder: (context, scroll) => Material(
        color: context.palette.surface,
        elevation: Elevations.floating,
        shape: const RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(Radii.l))),
        clipBehavior: Clip.antiAlias,
        child: ListView(
          controller: scroll,
          padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom),
          children: [
            const _Handle(),
            if (faces) FacesSheet(itemId: id, onFace: onFace, onDone: onDone) else _DetailsBody(id: id, onFace: onFace),
          ],
        ),
      ),
    ),
  );
}

class _DetailsBody extends ConsumerWidget {
  const _DetailsBody({required this.id, required this.onFace});

  final String id;
  final ValueChanged<FaceInItem?> onFace;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = ref.watch(viewerItemProvider(id));
    final details = item.value?.details;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: switch (item) {
        _ when details != null => _rows(context, details)..insert(1, DetailsPeople(itemId: id, onOpen: onFace)),
        AsyncValue(hasValue: true) => const [
          SizedBox(
            height: 240,
            child: StateView.empty(icon: Icons.hide_image_outlined, title: 'This file is no longer in the library'),
          ),
        ],
        AsyncError() => [
          SizedBox(
            height: 240,
            child: StateView.error(
              title: loadFailed,
              action: AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: () => ref.invalidate(viewerItemProvider(id)),
                label: tryAgain,
              ),
            ),
          ),
        ],
        _ => const [SizedBox(height: 240, child: StateView.loading())],
      },
    );
  }

  /// Each row only when known.
  static List<Widget> _rows(BuildContext context, ItemDetails d) {
    final text = Theme.of(context).textTheme;
    final taken = d.takenAt;
    final exposure = _exposure(d);
    final place = d.place;
    return [
      Padding(
        padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
        child: SelectableText(
          '${dayTitle(taken, thisYear: DateTime.now().year)} · ${formatTime(taken)}',
          style: text.titleMedium,
        ),
      ),
      _Row(
        icon: Icons.image_outlined,
        title: d.name,
        value: [
          [
            if ((d.width, d.height) case (final w?, final h?)) '${_megapixels(w * h)} MP',
            formatBytes(d.sizeBytes),
            ?d.mimeType,
          ].join(' · '),
          if ((d.width, d.height) case (final w?, final h?)) '$w × $h${d.rotated ? ' (rotated)' : ''}',
          if (d.folderPath.isNotEmpty) d.folderPath,
        ].join('\n'),
      ),
      _Row(
        icon: Icons.schedule,
        title: d.utcOffset == null ? 'Time zone unknown' : _utcOffset(d.utcOffset!),
        value: d.dateFromFile ? 'No date in the file; using the file\'s date' : null,
      ),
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

/// The grab bar at the panel's top.
class _Handle extends StatelessWidget {
  const _Handle();

  @override
  Widget build(BuildContext context) => Center(
    child: Container(
      width: 32,
      height: 4,
      margin: const EdgeInsets.symmetric(vertical: Space.m),
      decoration: BoxDecoration(
        color: context.palette.muted.withValues(alpha: 0.4),
        borderRadius: BorderRadius.circular(Radii.pill),
      ),
    ),
  );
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

String _megapixels(int pixels) => (pixels / 1e6).toStringAsFixed(pixels >= 1e6 ? 0 : 1);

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

String _place(Place p) => [p.city, p.region, p.country].whereType<String>().join(', ');
