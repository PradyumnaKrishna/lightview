// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../../domain/models/drive_folders.dart';
import '../../../domain/models/item_details.dart';
import '../../../domain/models/people.dart';
import '../../../domain/models/search_query.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/folders_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../routing/routes.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/list_row.dart';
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
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, space) => NotificationListener<DraggableScrollableNotification>(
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
          child: Stack(
            children: [
              ListView(
                controller: scroll,
                padding: EdgeInsets.only(top: minTouchTarget, bottom: MediaQuery.paddingOf(context).bottom),
                children: [_Content(id: id, faces: faces, onFace: onFace, onDone: onDone)],
              ),
              Positioned(
                top: 0,
                left: 0,
                right: 0,
                child: _Handle(
                  onDrag: (down) => controller.jumpTo((controller.size - down / space.maxHeight).clamp(0.0, tallest)),
                  onEnd: (velocity) => _settle(velocity / space.maxHeight),
                ),
              ),
            ],
          ),
        ),
      ),
    ),
  );

  /// As the sheet's own snapping: a fling goes on the way it went, a slow release to the nearest stop.
  void _settle(double velocity) {
    final stops = [0.0, if (faces) facesRest else rest, tallest];
    final size = controller.size;
    final target = switch (velocity) {
      > _fling => stops.lastWhere((s) => s < size - 0.01, orElse: () => 0),
      < -_fling => stops.firstWhere((s) => s > size + 0.01, orElse: () => tallest),
      _ => stops.reduce((a, b) => (a - size).abs() <= (b - size).abs() ? a : b),
    };
    unawaited(controller.animateTo(target, duration: Motion.normal, curve: Motion.standard));
  }

  /// In sheet heights a second.
  static const _fling = 0.5;
}

/// The details beside the photo, where the window is wide enough for both.
class DetailsSide extends StatelessWidget {
  const DetailsSide({
    super.key,
    required this.id,
    required this.faces,
    required this.onFace,
    required this.onDone,
    required this.onClose,
  });

  /// Null while the item paged to is read.
  final String? id;
  final bool faces;
  final ValueChanged<FaceInItem?> onFace;
  final VoidCallback onDone;
  final VoidCallback onClose;

  static const double width = 360;

  @override
  Widget build(BuildContext context) => SizedBox(
    width: width,
    child: Material(
      color: context.palette.surface,
      child: SafeArea(
        left: false,
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.only(left: Space.l, right: Space.xs, top: Space.xs),
              child: Row(
                children: [
                  Expanded(child: Text(context.l10n.viewerInfo, style: Theme.of(context).textTheme.titleLarge)),
                  CloseButton(onPressed: onClose),
                ],
              ),
            ),
            if (id case final id?)
              Expanded(
                child: ListView(
                  key: ValueKey((id, faces)),
                  children: [_Content(id: id, faces: faces, onFace: onFace, onDone: onDone)],
                ),
              ),
          ],
        ),
      ),
    ),
  );
}

class _Content extends StatelessWidget {
  const _Content({required this.id, required this.faces, required this.onFace, required this.onDone});

  final String id;
  final bool faces;
  final ValueChanged<FaceInItem?> onFace;
  final VoidCallback onDone;

  @override
  Widget build(BuildContext context) =>
      faces ? FacesSheet(itemId: id, onFace: onFace, onDone: onDone) : _DetailsBody(id: id, onFace: onFace);
}

class _DetailsBody extends ConsumerWidget {
  const _DetailsBody({required this.id, required this.onFace});

  final String id;
  final ValueChanged<FaceInItem?> onFace;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = ref.watch(viewerItemProvider(id));
    final details = item.value?.details;
    final source = ref.watch(
      libraryFoldersProvider.select((folders) => folders.value?.where((f) => f.id == details?.folderId).firstOrNull),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: switch (item) {
        _ when details != null => _rows(context, details, source)..insert(0, DetailsPeople(itemId: id, onOpen: onFace)),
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

  static List<Widget> _rows(BuildContext context, ItemDetails d, LibraryFolder? source) {
    final l10n = context.l10n;
    final taken = d.takenAt;
    final exposure = _exposure(l10n, d);
    final place = d.place;
    final folder = d.folderPath;
    // Within its source: the phone's own from their relative path, a Drive item from the added folder down.
    final path = [if (source != null && !source.onPhone) source.name, if (folder.isNotEmpty) folder, d.name].join('/');
    final folderName = folder.isNotEmpty
        ? folder.substring(folder.lastIndexOf('/') + 1)
        : (source == null || source.onPhone ? null : source.name);
    Widget row({required IconData icon, required String title, String? value, VoidCallback? onTap}) => ListRow(
      icon: icon,
      title: title,
      subtitle: value,
      selectable: onTap == null,
      chevron: onTap != null,
      onTap: onTap,
    );
    return [
      row(
        icon: Icons.schedule,
        title: l10n.viewerTakenAt(
          formatWeekday(l10n, taken, thisYear: DateTime.now().year),
          formatTime(l10n, taken),
          d.utcOffset == null ? l10n.viewerTimeZoneUnknown : l10n.viewerUtcOffset(_utcOffset(d.utcOffset!)),
        ),
        value: d.dateFromFile ? l10n.viewerDateFromFile : null,
      ),
      row(
        icon: Icons.image_outlined,
        title: [
          if ((d.width, d.height) case (final w?, final h?)) l10n.viewerMegapixels(_megapixels(w * h)),
          formatBytes(l10n, d.sizeBytes),
          ?d.mimeType,
        ].join(' · '),
        value: switch ((d.width, d.height)) {
          (final w?, final h?) => d.rotated ? l10n.viewerDimensionsRotated(w, h) : l10n.viewerDimensions(w, h),
          _ => null,
        },
      ),
      row(
        icon: Icons.folder_outlined,
        title: folderName ?? path,
        value: folderName == null ? null : path,
        onTap: folder.isEmpty ? null : () => context.push(Routes.cloudSubfolder(d.folderId, folder)),
      ),
      if (d.duration case final duration?)
        row(icon: Icons.timer_outlined, title: l10n.viewerDuration, value: formatDuration(duration)),
      if (d.camera != null || d.lens != null)
        row(
          icon: Icons.photo_camera_outlined,
          title: d.camera ?? l10n.viewerCamera,
          value: d.lens,
          onTap: switch (d.camera) {
            final camera? => () => _search(context, (value: CameraFilter(camera), label: camera)),
            null => null,
          },
        ),
      if (exposure.isNotEmpty) row(icon: Icons.exposure, title: l10n.viewerExposure, value: exposure),
      if (place != null || d.latitude != null)
        row(
          icon: Icons.place_outlined,
          title: place == null ? l10n.viewerLocation : _place(place),
          value: switch ((d.latitude, d.longitude)) {
            (final lat?, final lon?) => '${lat.toStringAsFixed(5)}, ${lon.toStringAsFixed(5)}',
            _ => null,
          },
          onTap: switch ((d.placeId, place)) {
            (final id?, final place?) => () => _search(context, (value: PlaceFilter(id), label: place.city)),
            _ => null,
          },
        ),
      if (d.description case final description?)
        row(icon: Icons.notes, title: l10n.viewerDescription, value: description),
      if (d.rating case final rating? when rating > 0)
        row(icon: Icons.star_outline, title: l10n.viewerRating, value: '★' * rating),
      if (d.isMotionPhoto) row(icon: Icons.motion_photos_on_outlined, title: l10n.viewerMotionPhoto),
      if (d.isLivePhoto) row(icon: Icons.motion_photos_auto_outlined, title: l10n.viewerLivePhoto),
      if (d.burstId case final burst?) row(icon: Icons.burst_mode_outlined, title: l10n.viewerBurst, value: burst),
      if (d.unreadable case final cause?)
        row(icon: Icons.warning_amber, title: l10n.viewerUnreadable, value: l10n.viewerUnreadableCause(cause.name)),
    ];
  }
}

/// Stays at the top as the details scroll, and drags the sheet wherever the list has scrolled to.
class _Handle extends StatelessWidget {
  const _Handle({required this.onDrag, required this.onEnd});

  final ValueChanged<double> onDrag;

  /// Downward, in logical pixels a second.
  final ValueChanged<double> onEnd;

  @override
  Widget build(BuildContext context) => GestureDetector(
    behavior: HitTestBehavior.opaque,
    onVerticalDragUpdate: (d) => onDrag(d.delta.dy),
    onVerticalDragEnd: (d) => onEnd(d.velocity.pixelsPerSecond.dy),
    child: Container(
      height: minTouchTarget,
      color: context.palette.surface,
      child: Center(
        child: Container(
          width: Space.xxl,
          height: 4,
          decoration: BoxDecoration(
            color: context.palette.muted.withValues(alpha: 0.4),
            borderRadius: BorderRadius.circular(Radii.pill),
          ),
        ),
      ),
    ),
  );
}

void _search(BuildContext context, Pick pick) => unawaited(context.push(Routes.search, extra: pick));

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
