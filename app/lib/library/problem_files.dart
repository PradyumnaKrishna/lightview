// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import '../browse/thumb_hash.dart';
import '../browse/timeline_items.dart';
import '../common/toast.dart';
import '../engine/engine_api.g.dart';
import '../formatting.dart';
import '../viewer/viewer_page.dart';
import 'settings_page.dart';

/// "N files need attention" on the Library page, shown only when there are some;
/// opens [ProblemFilesPage].
class ProblemFilesTile extends StatelessWidget {
  const ProblemFilesTile({super.key, required this.api, required this.statusStream, required this.count});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final int count;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Card.outlined(
      child: ListTile(
        leading: Icon(Icons.report_outlined, color: colors.error),
        title: Text(count == 1 ? '1 file needs attention' : '$count files need attention'),
        subtitle: const Text('Files that failed, were set aside, or can’t be shown on this phone'),
        trailing: const Icon(Icons.chevron_right),
        onTap: () => Navigator.of(context).push(
          MaterialPageRoute<void>(
            builder: (_) => ProblemFilesPage(api: api, statusStream: statusStream),
          ),
        ),
      ),
    );
  }
}

/// Every folder the latest listing could not read, and every file the engine is
/// retrying, has set aside, or cannot use, grouped by what the user can do about it,
/// with Retry and Ignore. Reloads when the status reports different counts. Hidden
/// files appear only as a count.
class ProblemFilesPage extends StatefulWidget {
  const ProblemFilesPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<ProblemFilesPage> createState() => _ProblemFilesPageState();
}

class _ProblemFilesPageState extends State<ProblemFilesPage> {
  List<ProblemMessage>? _problems;
  List<UnlistedFolderMessage> _folders = const [];
  StreamSubscription<StatusMessage>? _status;
  (int, int)? _counts;

  @override
  void initState() {
    super.initState();
    _load();
    _status = widget.statusStream.listen((status) {
      final counts = (status.problemFiles, status.unlistedFolders);
      if (_counts != null && counts != _counts) _load();
      _counts = counts;
    });
  }

  @override
  void dispose() {
    _status?.cancel();
    super.dispose();
  }

  Future<void> _load() async {
    final (problems, folders) = await (widget.api.problems(), widget.api.unlistedFolders()).wait;
    if (mounted) {
      setState(() {
        _problems = problems;
        _folders = folders;
      });
    }
  }

  Future<void> _act(Future<void> Function() action) async {
    await action();
    await _load();
  }

  Future<void> _listAgain() async {
    await widget.api.indexNow();
    if (mounted) showToast(context, 'Listing the library again');
  }

  @override
  Widget build(BuildContext context) {
    final problems = _problems;
    final retryable = problems?.any(
      (p) => !p.ignored && (p.kind == ProblemKind.waiting || p.kind == ProblemKind.setAside),
    );
    return Scaffold(
      appBar: AppBar(
        title: const Text('Sync issues'),
        actions: [
          if (retryable ?? false)
            TextButton(onPressed: () => _act(widget.api.retryAllProblems), child: const Text('Retry all')),
        ],
      ),
      body: switch (problems) {
        null => const Center(child: CircularProgressIndicator()),
        [] when _folders.isEmpty => const Center(child: Text('Nothing needs attention.')),
        final problems => ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            // A divider only between sections, none before the first.
            for (final (i, section) in [
              _folderSection(context),
              for (final group in _Group.values) _section(context, group, problems.where(group.holds).toList()),
            ].where((section) => section.isNotEmpty).indexed) ...[if (i > 0) const Divider(height: 32), ...section],
          ],
        ),
      },
    );
  }

  List<Widget> _section(BuildContext context, _Group group, List<ProblemMessage> problems) {
    if (problems.isEmpty) return const [];
    final shown = problems.where((p) => !p.hidden).toList();
    final hidden = problems.where((p) => p.hidden).toList();
    final rows = [
      for (final problem in shown) _ProblemRow(problem: problem, actions: _actionsFor(problem)),
      if (hidden.isNotEmpty)
        ListTile(
          leading: const SizedBox.square(dimension: 56, child: Icon(Icons.visibility_off_outlined)),
          title: Text(hidden.length == 1 ? '1 hidden item' : '${hidden.length} hidden items'),
          subtitle: const Text('Names are shown on the Hidden page only'),
          trailing: group.retryable
              ? TextButton(
                  onPressed: () => _act(() => widget.api.retryProblems([for (final p in hidden) p.id])),
                  child: const Text('Retry'),
                )
              : null,
        ),
    ];
    if (group == _Group.ignored) {
      return [
        ExpansionTile(
          title: Text('${group.title} (${problems.length})'),
          subtitle: Text(group.explanation),
          children: rows,
        ),
      ];
    }
    return [
      SettingGroupTitle(title: '${group.title} · ${problems.length}', subtitle: group.explanation, divider: false),
      ...rows,
    ];
  }

  List<Widget> _folderSection(BuildContext context) {
    if (_folders.isEmpty) return const [];
    return [
      ListTile(
        contentPadding: const EdgeInsets.fromLTRB(20, 8, 12, 0),
        title: Text(
          'Folders that couldn’t be listed · ${_folders.length}',
          style: Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w600),
        ),
        subtitle: const Text('Changes in them are found once they are listed.'),
        trailing: TextButton(onPressed: _listAgain, child: const Text('Retry')),
      ),
      for (final folder in _folders)
        ListTile(
          leading: const SizedBox.square(dimension: 56, child: Icon(Icons.folder_off_outlined)),
          title: Text(
            folder.path.isEmpty ? folder.folderName : folder.path,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
          subtitle: Text(
            folder.path.isEmpty ? listingReason(folder.cause) : '${folder.folderName} · ${listingReason(folder.cause)}',
          ),
        ),
    ];
  }

  /// Opens the item in the viewer, as far as this phone can show it.
  Future<void> _open(ProblemMessage problem) async {
    final details = await widget.api.itemDetails(problem.id);
    if (!mounted) return;
    if (details == null) {
      showToast(context, 'This file is no longer in the library.');
      return;
    }
    await Navigator.of(context)
        .push(viewerRoute(ViewerPage(api: widget.api, items: ListViewerItems([details.item]), initialIndex: 0)));
  }

  List<_Action> _actionsFor(ProblemMessage problem) => [
    _Action('Open', () => unawaited(_open(problem))),
    if (!problem.ignored && (problem.kind == ProblemKind.waiting || problem.kind == ProblemKind.setAside))
      _Action('Retry now', () => _act(() => widget.api.retryProblems([problem.id]))),
    if (problem.ignored)
      _Action('Stop ignoring', () => _act(() => widget.api.unignoreProblems([problem.id])))
    else
      _Action('Ignore', () => _act(() => widget.api.ignoreProblems([problem.id]))),
  ];
}

/// The page's sections, in order. A problem the user ignores is listed only under [ignored].
enum _Group {
  waiting('Waiting to retry', 'Tried again automatically.', retryable: true),
  setAside('Set aside', 'Tried again when you retry them or the file changes.', retryable: true),
  unreadable('Details can’t be read', 'Shown by their file date.'),
  undecodable('Can’t be shown on this phone', 'This phone can’t decode them.'),
  ignored('Ignored', 'Not counted as a sync issue, and not retried.');

  const _Group(this.title, this.explanation, {this.retryable = false});

  final String title;
  final String explanation;
  final bool retryable;

  bool holds(ProblemMessage p) => switch (this) {
    ignored => p.ignored,
    waiting => !p.ignored && p.kind == ProblemKind.waiting,
    setAside => !p.ignored && p.kind == ProblemKind.setAside,
    unreadable => !p.ignored && p.kind == ProblemKind.unreadable,
    undecodable => !p.ignored && p.kind == ProblemKind.undecodable,
  };
}

class _Action {
  const _Action(this.label, this.run);

  final String label;
  final VoidCallback run;
}

class _ProblemRow extends StatelessWidget {
  const _ProblemRow({required this.problem, required this.actions});

  final ProblemMessage problem;
  final List<_Action> actions;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final where = problem.folder.isEmpty
        ? formatBytes(problem.size)
        : '${problem.folder} · ${formatBytes(problem.size)}';
    // What is wrong stands out in colour (amber while it will be retried, red when
    // it is stuck); where the file is stays small and quiet beneath it.
    final retrying = problem.kind == ProblemKind.waiting;
    return ListTile(
      leading: SizedBox.square(dimension: 56, child: _Thumbnail(problem: problem)),
      title: Text(problem.name, maxLines: 1, overflow: TextOverflow.ellipsis),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            problemHeadline(problem, DateTime.now()),
            style: theme.textTheme.bodyMedium?.copyWith(color: retrying ? Colors.amber.shade700 : colors.error),
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
          ),
          Text(
            where,
            style: theme.textTheme.bodySmall?.copyWith(color: colors.onSurfaceVariant),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ],
      ),
      isThreeLine: true,
      onTap: () => _showDetails(context),
      trailing: PopupMenuButton<_Action>(
        tooltip: 'Actions',
        onSelected: (action) => action.run(),
        itemBuilder: (context) => [for (final a in actions) PopupMenuItem(value: a, child: Text(a.label))],
      ),
    );
  }

  Future<void> _showDetails(BuildContext context) => showDialog<void>(
    context: context,
    builder: (context) {
      final last = problem.lastAttemptAtMillis;
      final next = problem.nextAttemptAtMillis;
      final attempts = problem.attempts;
      return AlertDialog(
        title: Text(problem.name),
        content: SingleChildScrollView(
          child: ListBody(
            children: [
              Text(problemReason(problem, DateTime.now())),
              const SizedBox(height: 12),
              Text('Folder: ${problem.folder.isEmpty ? '(top level)' : problem.folder}'),
              Text('Size: ${formatBytes(problem.size)}'),
              if (attempts != null) Text('Attempts: $attempts of ${problem.maxAttempts}'),
              if (last != null) Text('Last tried: ${formatMoment(context, last)}'),
              if (next != null && problem.kind == ProblemKind.waiting) Text('Next try: ${formatMoment(context, next)}'),
              if (problem.detail case final detail?) ...[
                const SizedBox(height: 12),
                SelectableText(detail, style: Theme.of(context).textTheme.bodySmall),
              ],
            ],
          ),
        ),
        actions: [
          for (final a in actions)
            TextButton(
              onPressed: () {
                Navigator.pop(context);
                a.run();
              },
              child: Text(a.label),
            ),
          TextButton(onPressed: () => Navigator.pop(context), child: const Text('Close')),
        ],
      );
    },
  );
}

/// What went wrong and what happens next, in a few words for a row: "Couldn't read
/// from the cloud · retrying in 2 h", "Set aside after 6 tries", "Can't be shown on
/// this phone". The full sentence is [problemReason].
String problemHeadline(ProblemMessage p, DateTime now) {
  final cause = switch (p.cause) {
    ProblemCause.notFound => 'No longer in the cloud',
    ProblemCause.changed => 'Changed while it was read',
    ProblemCause.readFailed => 'Couldn’t read from the cloud',
    ProblemCause.interrupted => 'The app stopped while working on it',
    ProblemCause.other || null => 'The cloud returned an error',
  };
  return switch (p.kind) {
    ProblemKind.waiting => '$cause · retrying ${_inTime(p.nextAttemptAtMillis, now)}',
    ProblemKind.setAside => '$cause · set aside after ${p.attempts} tries',
    ProblemKind.unreadable => 'Details can’t be read · shown by its file date',
    ProblemKind.undecodable => p.isVideo ? 'This video can’t be played here' : 'Can’t be shown on this phone',
  };
}

/// One line saying what went wrong and what happens next, e.g. "Making the preview
/// failed: reading it from the cloud failed. Trying again in 2 h (attempt 3 of 6)."
String problemReason(ProblemMessage p, DateTime now) {
  final work = switch (p.stage) {
    ProblemStage.details => 'Reading its details',
    ProblemStage.preview => 'Making its preview',
  };
  final cause = switch (p.cause) {
    ProblemCause.notFound => 'it is no longer in the cloud',
    ProblemCause.changed => 'it changed while it was read',
    ProblemCause.readFailed => 'reading it from the cloud failed',
    ProblemCause.interrupted => 'the app was closed or ran out of memory while working on it',
    ProblemCause.other || null => 'the cloud returned an error',
  };
  return switch (p.kind) {
    ProblemKind.waiting =>
      '$work failed: $cause. Trying again ${_inTime(p.nextAttemptAtMillis, now)} '
          '(attempt ${(p.attempts ?? 0) + 1} of ${p.maxAttempts}).',
    ProblemKind.setAside => '$work failed ${p.attempts} times; last: $cause.',
    ProblemKind.unreadable => 'Its details can’t be read, so it shows by its file date.',
    ProblemKind.undecodable =>
      p.isVideo
          ? 'This phone can’t decode this video, so it has no poster frame.'
          : 'This phone can’t decode this photo, so it has no preview.',
  };
}

/// Why a folder could not be listed, in a few words.
String listingReason(ListingCause cause) => switch (cause) {
  ListingCause.notFound => 'It is no longer in the cloud',
  ListingCause.noAccess => 'The cloud refused access to it',
  ListingCause.unreachable => 'The cloud couldn’t be reached',
  ListingCause.other => 'The cloud returned an error',
};

String _inTime(int? atMillis, DateTime now) {
  if (atMillis == null) return 'soon';
  final wait = DateTime.fromMillisecondsSinceEpoch(atMillis).difference(now);
  if (wait.inMinutes < 1) return 'soon';
  if (wait.inHours < 1) return 'in ${wait.inMinutes} min';
  if (wait.inDays < 1) return 'in ${wait.inHours} h';
  return 'in ${wait.inDays} d';
}

class _Thumbnail extends StatelessWidget {
  const _Thumbnail({required this.problem});

  final ProblemMessage problem;

  @override
  Widget build(BuildContext context) {
    final path = problem.thumbnailPath;
    final hash = problem.thumbHash;
    final fallback = ColoredBox(
      color: Theme.of(context).colorScheme.surfaceContainerHighest,
      child: Icon(problem.isVideo ? Icons.movie_outlined : Icons.image_outlined),
    );
    final placeholder = hash == null ? fallback : Image(image: ThumbHashImage(hash), fit: BoxFit.cover);
    return ClipRRect(
      borderRadius: BorderRadius.circular(8),
      child: path == null
          ? placeholder
          : Image.file(
              File(path),
              fit: BoxFit.cover,
              cacheWidth: (56 * MediaQuery.devicePixelRatioOf(context)).round(),
              errorBuilder: (context, error, stack) => placeholder,
            ),
    );
  }
}
