// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:video_player/video_player.dart';

import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';

/// [onEnd] runs when the clip finishes or can't play, so the still shows again.
class MotionClip extends StatefulWidget {
  const MotionClip({super.key, required this.uri, required this.onEnd});

  final String uri;
  final VoidCallback onEnd;

  @override
  State<MotionClip> createState() => _MotionClipState();
}

class _MotionClipState extends State<MotionClip> {
  late final _controller = VideoPlayerController.contentUri(Uri.parse(widget.uri));
  var _ended = false;

  @override
  void initState() {
    super.initState();
    _controller.addListener(_watch);
    unawaited(_start());
  }

  Future<void> _start() async {
    try {
      await _controller.initialize();
      await _controller.play();
    } on Exception {
      _end();
    }
  }

  void _watch() {
    final value = _controller.value;
    if (value.hasError || (value.isInitialized && !value.isPlaying && value.position >= value.duration)) _end();
  }

  void _end() {
    if (_ended || !mounted) return;
    _ended = true;
    widget.onEnd();
  }

  @override
  void dispose() {
    _controller.removeListener(_watch);
    unawaited(_controller.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return ValueListenableBuilder(
      valueListenable: _controller,
      builder: (context, value, _) {
        final length = value.duration.inMilliseconds;
        return Stack(
          fit: StackFit.expand,
          children: [
            if (value.isInitialized)
              Center(
                child: AspectRatio(aspectRatio: value.aspectRatio, child: VideoPlayer(_controller)),
              ),
            if (!value.isInitialized || value.isBuffering)
              Center(
                child: Semantics(
                  label: 'Loading motion',
                  child: SizedBox.square(
                    dimension: IconSizes.regular,
                    child: CircularProgressIndicator(strokeWidth: 2.5, color: palette.onMedia),
                  ),
                ),
              ),
            if (value.isInitialized && length > 0)
              Align(
                alignment: Alignment.bottomCenter,
                child: LinearProgressIndicator(
                  minHeight: 3,
                  value: (value.position.inMilliseconds / length).clamp(0.0, 1.0),
                  color: palette.onMedia,
                  backgroundColor: palette.onMedia.withValues(alpha: 0.25),
                ),
              ),
          ],
        );
      },
    );
  }
}
