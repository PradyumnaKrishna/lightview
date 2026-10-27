// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';

/// Shows everything known about one item in a bottom sheet.
Future<void> showItemDetails(BuildContext context, EngineHostApi api, String id) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (context) => DraggableScrollableSheet(
      expand: false,
      initialChildSize: 0.6,
      maxChildSize: 0.95,
      builder: (context, scroll) => FutureBuilder<ItemDetailsMessage?>(
        future: api.itemDetails(id),
        builder: (context, snapshot) {
          final details = snapshot.data;
          if (snapshot.hasError) return Center(child: Text('Could not load details: ${snapshot.error}'));
          if (snapshot.connectionState != ConnectionState.done) return const Center(child: CircularProgressIndicator());
          if (details == null) return const Center(child: Text('This file is no longer in the library.'));
          return ListView(controller: scroll, children: _rows(context, details));
        },
      ),
    ),
  );
}

List<Widget> _rows(BuildContext context, ItemDetailsMessage d) {
  final item = d.item;
  final localizations = MaterialLocalizations.of(context);
  final taken = DateTime.fromMillisecondsSinceEpoch(item.localDateTimeMillis, isUtc: true);
  final takenText =
      '${localizations.formatFullDate(taken)}, '
      '${localizations.formatTimeOfDay(TimeOfDay.fromDateTime(taken), alwaysUse24HourFormat: true)}';
  final offset = d.utcOffsetMinutes;
  final sideways = (item.orientation ?? 1) >= 5;
  final (w, h) = sideways ? (item.height, item.width) : (item.width, item.height);
  final exposure = [
    if (d.fNumber != null) 'f/${d.fNumber!.toStringAsFixed(1)}',
    if (d.exposureTime != null) '${d.exposureTime} s',
    if (d.iso != null) 'ISO ${d.iso}',
    if (d.focalLength != null) '${d.focalLength!.toStringAsFixed(d.focalLength! % 1 == 0 ? 0 : 1)} mm',
  ].join(' · ');
  final camera = [d.make, d.model].whereType<String>().join(' ');

  Widget row(IconData icon, String title, String? value) =>
      ListTile(leading: Icon(icon), title: Text(title), subtitle: value == null ? null : SelectableText(value));

  return [
    ListTile(title: Text(item.name, style: Theme.of(context).textTheme.titleMedium)),
    row(
      Icons.event,
      'Taken',
      '$takenText\n${offset == null ? 'Time zone unknown' : 'UTC${_offset(offset)}'}'
          '${d.dateSource == 'FileModified' ? ' · no date in file; using the file date' : ''}',
    ),
    if (w != null && h != null) row(Icons.aspect_ratio, 'Size', '$w × $h${sideways ? ' (rotated)' : ''}'),
    if (item.durationMs != null)
      row(Icons.timer_outlined, 'Duration', formatDuration(Duration(milliseconds: item.durationMs!))),
    if (camera.isNotEmpty || d.lens != null)
      row(Icons.photo_camera_outlined, camera.isEmpty ? 'Camera' : camera, d.lens),
    if (exposure.isNotEmpty) row(Icons.exposure, 'Exposure', exposure),
    if (d.latitude != null && d.longitude != null)
      row(
        Icons.place_outlined,
        d.place ?? 'Location',
        '${d.latitude!.toStringAsFixed(5)}, ${d.longitude!.toStringAsFixed(5)}',
      ),
    if (d.description != null) row(Icons.notes, 'Description', d.description),
    if (d.rating != null) row(Icons.star_outline, 'Rating', '★' * d.rating!),
    if (item.isMotionPhoto) row(Icons.motion_photos_on_outlined, 'Motion photo', null),
    if (item.isLivePhoto) row(Icons.motion_photos_auto_outlined, 'Live Photo', null),
    if (d.burstId != null) row(Icons.burst_mode_outlined, 'Burst', d.burstId),
    row(
      Icons.insert_drive_file_outlined,
      'File',
      '${d.folderPath.isEmpty ? '' : '${d.folderPath}/'}${item.name}\n'
          '${formatBytes(d.sizeBytes)}${d.mimeType == null ? '' : ' · ${d.mimeType}'}',
    ),
    if (d.unreadableReason != null) row(Icons.warning_amber, 'Metadata could not be read', d.unreadableReason),
  ];
}

String _offset(int minutes) {
  final sign = minutes < 0 ? '-' : '+';
  final abs = minutes.abs();
  return '$sign${(abs ~/ 60).toString().padLeft(2, '0')}:${(abs % 60).toString().padLeft(2, '0')}';
}
