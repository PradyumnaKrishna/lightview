// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:video_player/video_player.dart';

import '../../../ui/format.dart';
import '../../../ui/image_cache.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import 'viewer_notice.dart';

/// A video streamed from Drive through the engine's byte-range provider, so seeking
/// reads only nearby blocks. It gets ready as its page opens;
/// its poster shows until then. The controls sit above the bottom bar and fade with the
/// bars ([controlsVisible]); a tap elsewhere toggles the bars, as on a photo.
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
  var _failed = false;

  @override
  void initState() {
    super.initState();
    _open();
  }

  void _open() {
    _controller = VideoPlayerController.contentUri(Uri.parse(widget.uri));
    _failed = false;
    _controller.initialize().then(
      (_) {
        if (mounted) setState(() {});
      },
      onError: (Object _) {
        if (mounted) setState(() => _failed = true);
      },
    );
  }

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
          if (_failed || value.hasError)
            ViewerNotice("This video can't be played right now. Check the connection and try again.", retry: _retry)
          else if (!value.isInitialized)
            const Center(child: CircularProgressIndicator())
          else ...[
            if (!value.isPlaying && value.position == Duration.zero)
              Center(
                child: IconButton(
                  icon: Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
                  tooltip: 'Play',
                  onPressed: _controller.play,
                ),
              ),
            Positioned(
              left: 0,
              right: 0,
              // Above the viewer's bottom bar.
              bottom: MediaQuery.paddingOf(context).bottom + 88,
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

/// Play or pause, where the video is with a slider to seek, how long it is, and mute.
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
            tooltip: value.isPlaying ? 'Pause' : 'Play',
            onPressed: value.isPlaying ? controller.pause : controller.play,
          ),
          Text(formatLength(value.position), style: style),
          Expanded(
            child: Semantics(
              label: 'Seek',
              child: Slider(
                value: value.position.inMilliseconds.clamp(0, length).toDouble(),
                max: length > 0 ? length.toDouble() : 1,
                semanticFormatterCallback: (_) => formatLength(value.position),
                onChanged: length > 0 ? (ms) => controller.seekTo(Duration(milliseconds: ms.round())) : null,
              ),
            ),
          ),
          Text(formatLength(value.duration), style: style),
          IconButton(
            icon: Icon(value.volume == 0 ? Icons.volume_off : Icons.volume_up, color: palette.onMedia),
            tooltip: value.volume == 0 ? 'Unmute' : 'Mute',
            onPressed: () => controller.setVolume(value.volume == 0 ? 1 : 0),
          ),
        ],
      ),
    );
  }
}
