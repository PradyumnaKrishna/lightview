// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/item_details.dart';
import '../../../domain/models/people.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/state_view.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import 'details_people.dart';
import 'faces_sheet.dart';

/// Part of the viewer rather than a route over it, so the photo above stays tappable.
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
        AsyncValue(hasValue: true) => [
          SizedBox(
            height: 240,
            child: StateView.empty(icon: Icons.hide_image_outlined, title: context.l10n.viewerGone),
          ),
        ],
        AsyncError() => [
          SizedBox(
            height: 240,
            child: StateView.error(
              title: context.l10n.commonLoadFailed,
              action: AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: () => ref.invalidate(viewerItemProvider(id)),
                label: context.l10n.commonTryAgain,
              ),
            ),
          ),
        ],
        _ => const [SizedBox(height: 240, child: StateView.loading())],
      },
    );
  }

  static List<Widget> _rows(BuildContext context, ItemDetails d) {
    final text = Theme.of(context).textTheme;
    final l10n = context.l10n;
    final taken = d.takenAt;
    final exposure = _exposure(l10n, d);
    final place = d.place;
    return [
      Padding(
        padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
        child: SelectableText(
          l10n.viewerDateTime(formatWeekday(l10n, taken, thisYear: DateTime.now().year), formatTime(l10n, taken)),
          style: text.titleMedium,
        ),
      ),
      _Row(
        icon: Icons.image_outlined,
        title: d.name,
        value: [
          [
            if ((d.width, d.height) case (final w?, final h?)) l10n.viewerMegapixels(_megapixels(w * h)),
            formatBytes(l10n, d.sizeBytes),
            ?d.mimeType,
          ].join(' · '),
          if ((d.width, d.height) case (final w?, final h?))
            d.rotated ? l10n.viewerDimensionsRotated(w, h) : l10n.viewerDimensions(w, h),
          if (d.folderPath.isNotEmpty) d.folderPath,
        ].join('\n'),
      ),
      _Row(
        icon: Icons.schedule,
        title: d.utcOffset == null ? l10n.viewerTimeZoneUnknown : l10n.viewerUtcOffset(_utcOffset(d.utcOffset!)),
        value: d.dateFromFile ? l10n.viewerDateFromFile : null,
      ),
      if (d.duration case final duration?)
        _Row(icon: Icons.timer_outlined, title: l10n.viewerDuration, value: formatDuration(duration)),
      if (d.camera != null || d.lens != null)
        _Row(icon: Icons.photo_camera_outlined, title: d.camera ?? l10n.viewerCamera, value: d.lens),
      if (exposure.isNotEmpty) _Row(icon: Icons.exposure, title: l10n.viewerExposure, value: exposure),
      if (place != null || d.latitude != null)
        _Row(
          icon: Icons.place_outlined,
          title: place == null ? l10n.viewerLocation : _place(place),
          value: switch ((d.latitude, d.longitude)) {
            (final lat?, final lon?) => '${lat.toStringAsFixed(5)}, ${lon.toStringAsFixed(5)}',
            _ => null,
          },
        ),
      if (d.description case final description?)
        _Row(icon: Icons.notes, title: l10n.viewerDescription, value: description),
      if (d.rating case final rating? when rating > 0)
        _Row(icon: Icons.star_outline, title: l10n.viewerRating, value: '★' * rating),
      if (d.isMotionPhoto) _Row(icon: Icons.motion_photos_on_outlined, title: l10n.viewerMotionPhoto),
      if (d.isLivePhoto) _Row(icon: Icons.motion_photos_auto_outlined, title: l10n.viewerLivePhoto),
      if (d.burstId case final burst?) _Row(icon: Icons.burst_mode_outlined, title: l10n.viewerBurst, value: burst),
      if (d.unreadable case final cause?)
        _Row(icon: Icons.warning_amber, title: l10n.viewerUnreadable, value: l10n.viewerUnreadableCause(cause.name)),
    ];
  }
}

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

String _utcOffset(Duration offset) {
  final minutes = offset.inMinutes.abs();
  final sign = offset.isNegative ? '-' : '+';
  return '$sign${(minutes ~/ 60).toString().padLeft(2, '0')}:${(minutes % 60).toString().padLeft(2, '0')}';
}

String _exposure(AppLocalizations l10n, ItemDetails d) => [
  if (d.fNumber case final f?) l10n.viewerFNumber(f.toStringAsFixed(1)),
  if (d.exposureTime case final t?) l10n.viewerExposureTime(t),
  if (d.iso case final iso?) l10n.viewerIso(iso),
  if (d.focalLength case final mm?) l10n.viewerFocalLength(mm.toStringAsFixed(mm % 1 == 0 ? 0 : 1)),
].join(' · ');

String _place(Place p) => [p.city, p.region, p.country].whereType<String>().join(', ');
