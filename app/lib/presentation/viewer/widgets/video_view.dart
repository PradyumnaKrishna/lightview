// SPDX-License-Identifier: GPL-3.0-or-later

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:video_player/video_player.dart';

import '../../../l10n/l10n.dart';
import '../../../ui/components/spinner.dart';
import '../../../ui/format.dart';
import '../../../ui/image_cache.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import 'viewer_bottom_bar.dart';
import 'viewer_notice.dart';

/// Streamed through the engine's byte-range provider, so seeking reads only nearby blocks.
class VideoView extends StatefulWidget {
  const VideoView({super.key, required this.uri, this.posterPath, required this.controlsVisible});

  final String uri;
  final String? posterPath;
  final bool controlsVisible;

  @override
  State<VideoView> createState() => _VideoViewState();
}

class _VideoViewState extends State<VideoView> {
  late VideoPlayerController _controller;
  Object? _failure;

  @override
  void initState() {
    super.initState();
    _open();
  }

  void _open() {
    final controller = VideoPlayerController.contentUri(Uri.parse(widget.uri));
    _controller = controller;
    _failure = null;
    controller.initialize().then(
      (_) {
        if (mounted && identical(_controller, controller)) setState(() {});
      },
      onError: (Object error) {
        if (mounted && identical(_controller, controller)) setState(() => _failure = error);
      },
    );
  }

  /// ExoPlayer names its renderer when the phone's video decoder gave up; a read that failed is a source error.
  static bool _undecodable(Object failure) => failure.toString().contains('VideoRenderer error');

  void _retry() {
    unawaited(_controller.dispose());
    setState(_open);
  }

  @override
  void dispose() {
    unawaited(_controller.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final poster = widget.posterPath;
    return ValueListenableBuilder(
      valueListenable: _controller,
      builder: (context, value, _) => Stack(
        fit: StackFit.expand,
        children: [
          if (!value.isInitialized && poster != null) Image(image: ViewerImage(poster), fit: BoxFit.contain),
          if (value.isInitialized)
            Center(
              child: AspectRatio(aspectRatio: value.aspectRatio, child: VideoPlayer(_controller)),
            ),
          if (_failure ?? value.errorDescription case final failure?)
            _undecodable(failure)
                ? ViewerNotice(context.l10n.viewerVideoCantPlay)
                : ViewerNotice(context.l10n.viewerVideoFailed, retry: _retry)
          else if (!value.isInitialized)
            Center(
              child: Spinner(size: IconSizes.large, color: palette.onMedia),
            )
          else ...[
            if (!value.isPlaying && value.position == Duration.zero)
              Center(
                child: IconButton(
                  icon: Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
                  tooltip: context.l10n.viewerPlay,
                  onPressed: _controller.play,
                ),
              ),
            Positioned(
              left: 0,
              right: 0,
              bottom: MediaQuery.paddingOf(context).bottom + ViewerBottomBar.height + Space.s,
              child: IgnorePointer(
                ignoring: !widget.controlsVisible,
                child: AnimatedOpacity(
                  opacity: widget.controlsVisible ? 1 : 0,
                  duration: Motion.fast,
                  child: _VideoControls(controller: _controller, value: value),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _VideoControls extends StatelessWidget {
  const _VideoControls({required this.controller, required this.value});

  final VideoPlayerController controller;
  final VideoPlayerValue value;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final style = context.textStyles.onMedia;
    final length = value.duration.inMilliseconds;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.m),
      child: Row(
        children: [
          IconButton(
            icon: Icon(value.isPlaying ? Icons.pause : Icons.play_arrow, color: palette.onMedia),
            tooltip: value.isPlaying ? context.l10n.viewerPause : context.l10n.viewerPlay,
            onPressed: value.isPlaying ? controller.pause : controller.play,
          ),
          Text(formatDuration(value.position), style: style),
          Expanded(
            child: Semantics(
              label: context.l10n.viewerSeek,
              child: Slider(
                value: value.position.inMilliseconds.clamp(0, length).toDouble(),
                max: length > 0 ? length.toDouble() : 1,
                semanticFormatterCallback: (_) => formatDuration(value.position),
                onChanged: length > 0 ? (ms) => controller.seekTo(Duration(milliseconds: ms.round())) : null,
              ),
            ),
          ),
          Text(formatDuration(value.duration), style: style),
          IconButton(
            icon: Icon(value.volume == 0 ? Icons.volume_off : Icons.volume_up, color: palette.onMedia),
            tooltip: value.volume == 0 ? context.l10n.viewerUnmute : context.l10n.viewerMute,
            onPressed: () => controller.setVolume(value.volume == 0 ? 1 : 0),
          ),
        ],
      ),
    );
  }
}
