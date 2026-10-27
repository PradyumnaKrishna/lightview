// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../browse/item_grid_page.dart';
import '../engine/engine_api.g.dart';

/// Searches the library by words (names, folders, cameras, places, album names) and
/// filters. Results open as a grid page, where they can be selected and opened.
class SearchPage extends StatefulWidget {
  const SearchPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<SearchPage> createState() => _SearchPageState();
}

class _SearchPageState extends State<SearchPage> {
  final _text = TextEditingController();
  late final Future<List<String>> _cameras = widget.api.cameras();
  MediaFilter _media = MediaFilter.any;
  String? _camera;
  DateTimeRange? _dates;
  bool _favoritesOnly = false;
  bool _withLocation = false;

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  static String _date(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

  SearchMessage get _query => SearchMessage(
    text: _text.text,
    fromDate: _dates == null ? null : _date(_dates!.start),
    toDate: _dates == null ? null : _date(_dates!.end),
    media: _media,
    camera: _camera,
    favoritesOnly: _favoritesOnly,
    withLocation: _withLocation,
  );

  /// What the results page is titled: the words, or the filters when there are none.
  String get _title {
    final words = _text.text.trim();
    if (words.isNotEmpty) return '"$words"';
    return [
      if (_media != MediaFilter.any) _mediaLabel(_media),
      ?_camera,
      if (_favoritesOnly) 'Favorites',
      if (_withLocation) 'With location',
      if (_dates != null) '${_date(_dates!.start)} – ${_date(_dates!.end)}',
    ].join(', ').ifEmpty('Everything');
  }

  void _search() {
    final query = _query;
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ItemGridPage(
          api: widget.api,
          statusStream: widget.statusStream,
          title: _title,
          load: () => widget.api.search(query),
          empty: 'Nothing matches. Words match names, folders, cameras, places and album names.',
        ),
      ),
    );
  }

  Future<void> _pickDates() async {
    final now = DateTime.now();
    final picked = await showDateRangePicker(
      context: context,
      firstDate: DateTime(1990),
      lastDate: DateTime(now.year + 1),
      initialDateRange: _dates,
    );
    if (picked != null) setState(() => _dates = picked);
  }

  static String _mediaLabel(MediaFilter filter) => switch (filter) {
    MediaFilter.any => 'Everything',
    MediaFilter.photos => 'Photos',
    MediaFilter.videos => 'Videos',
    MediaFilter.motionPhotos => 'Motion photos',
  };

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Search')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          TextField(
            controller: _text,
            textInputAction: TextInputAction.search,
            onSubmitted: (_) => _search(),
            decoration: const InputDecoration(
              prefixIcon: Icon(Icons.search),
              hintText: 'Places, folders, cameras, albums, file names',
              border: OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 16),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              for (final filter in MediaFilter.values)
                ChoiceChip(
                  label: Text(_mediaLabel(filter)),
                  selected: _media == filter,
                  onSelected: (_) => setState(() => _media = filter),
                ),
            ],
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              FilterChip(
                label: const Text('Favorites'),
                selected: _favoritesOnly,
                onSelected: (on) => setState(() => _favoritesOnly = on),
              ),
              FilterChip(
                label: const Text('With location'),
                selected: _withLocation,
                onSelected: (on) => setState(() => _withLocation = on),
              ),
              InputChip(
                avatar: const Icon(Icons.date_range, size: 18),
                label: Text(_dates == null ? 'Any date' : '${_date(_dates!.start)} – ${_date(_dates!.end)}'),
                onPressed: _pickDates,
                onDeleted: _dates == null ? null : () => setState(() => _dates = null),
              ),
            ],
          ),
          const SizedBox(height: 16),
          FutureBuilder<List<String>>(
            future: _cameras,
            builder: (context, snapshot) {
              final cameras = snapshot.data ?? const [];
              if (cameras.isEmpty) return const SizedBox.shrink();
              return DropdownButtonFormField<String?>(
                initialValue: _camera,
                decoration: const InputDecoration(labelText: 'Camera', border: OutlineInputBorder()),
                items: [
                  const DropdownMenuItem(child: Text('Any camera')),
                  for (final camera in cameras) DropdownMenuItem(value: camera, child: Text(camera)),
                ],
                onChanged: (camera) => setState(() => _camera = camera),
              );
            },
          ),
          const SizedBox(height: 24),
          FilledButton.icon(onPressed: _search, icon: const Icon(Icons.search), label: const Text('Search')),
        ],
      ),
    );
  }
}

extension on String {
  String ifEmpty(String fallback) => isEmpty ? fallback : this;
}
