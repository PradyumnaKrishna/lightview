// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';

import '../../../ui/tokens.dart';

/// The zoom carries over when [child] changes, so the original replacing the preview keeps
/// the same part on screen. One finger pans only while zoomed; otherwise it belongs to the pages.
class ZoomableImage extends StatefulWidget {
  const ZoomableImage({
    super.key,
    required this.imageSize,
    required this.onZoomChanged,
    this.onAtLimit,
    required this.child,
  });

  final Size imageSize;
  final ValueChanged<bool> onZoomChanged;

  final ValueChanged<bool>? onAtLimit;
  final Widget child;

  /// How far a box of [box] logical pixels showing [image] pixels zooms: until one image
  /// pixel covers 1.5 screen pixels, and at least 2.5×, even for a small image.
  static double maxScale({required Size box, required Size image, required double devicePixelRatio}) {
    final fitted = math.min(box.width / image.width, box.height / image.height) * devicePixelRatio;
    return math.max(2.5, 1.5 / fitted);
  }

  @override
  State<ZoomableImage> createState() => _ZoomableImageState();
}

class _ZoomableImageState extends State<ZoomableImage> with SingleTickerProviderStateMixin {
  final _transform = TransformationController();
  late final _zoom = AnimationController(vsync: this, duration: Motion.normal);
  late final _zoomCurve = CurvedAnimation(parent: _zoom, curve: Motion.enter);
  Animation<Matrix4>? _zoomTween;
  Offset _doubleTapAt = Offset.zero;

  double _maxScale = 2.5;

  Matrix4 _gestureStart = Matrix4.identity();
  Offset _anchor = Offset.zero;

  bool _panning = false;

  @override
  void initState() {
    super.initState();
    _zoom
      ..addListener(() => _transform.value = _zoomTween!.value)
      ..addStatusListener((status) {
        if (status == AnimationStatus.completed) _settled();
      });
  }

  @override
  void dispose() {
    _zoomCurve.dispose();
    _zoom.dispose();
    _transform.dispose();
    super.dispose();
  }

  bool get _zoomed => _transform.value.getMaxScaleOnAxis() > 1.01;

  void _settled() {
    widget.onZoomChanged(_zoomed);
    widget.onAtLimit?.call(_zoomed && _transform.value.getMaxScaleOnAxis() >= _maxScale * 0.95);
  }

  void _onScaleStart(ScaleStartDetails details) {
    _zoom.stop();
    _gestureStart = _transform.value.clone();
    _anchor = MatrixUtils.transformPoint(Matrix4.inverted(_gestureStart), details.localFocalPoint);
    _panning = _zoomed;
  }

  void _onScaleUpdate(ScaleUpdateDetails details, Size size) {
    if (details.pointerCount < 2 && !_panning) return;
    final scale = (_gestureStart.getMaxScaleOnAxis() * details.scale).clamp(1.0, _maxScale);
    final dx = (details.localFocalPoint.dx - _anchor.dx * scale).clamp(size.width * (1 - scale), 0.0);
    final dy = (details.localFocalPoint.dy - _anchor.dy * scale).clamp(size.height * (1 - scale), 0.0);
    _transform.value = Matrix4.identity()
      ..translateByDouble(dx, dy, 0, 1)
      ..scaleByDouble(scale, scale, 1, 1);
  }

  void _onScaleEnd() {
    if (!_zoomed) _transform.value = Matrix4.identity();
    _settled();
  }

  void _toggleZoom() {
    final Matrix4 target;
    if (_zoomed) {
      target = Matrix4.identity();
    } else {
      final scale = math.min(2.5, _maxScale);
      target = Matrix4.identity()
        ..translateByDouble(-_doubleTapAt.dx * (scale - 1), -_doubleTapAt.dy * (scale - 1), 0, 1)
        ..scaleByDouble(scale, scale, 1, 1);
    }
    _zoomTween = Matrix4Tween(begin: _transform.value, end: target).animate(_zoomCurve);
    _zoom.forward(from: 0);
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final size = constraints.biggest;
      _maxScale = ZoomableImage.maxScale(
        box: size,
        image: widget.imageSize,
        devicePixelRatio: MediaQuery.devicePixelRatioOf(context),
      );
      return GestureDetector(
        onDoubleTapDown: (details) => _doubleTapAt = details.localPosition,
        onDoubleTap: _toggleZoom,
        child: RawGestureDetector(
          gestures: {
            _EagerScaleGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerScaleGestureRecognizer>(
              _EagerScaleGestureRecognizer.new,
              (recognizer) => recognizer
                ..onStart = _onScaleStart
                ..onUpdate = ((details) => _onScaleUpdate(details, size))
                ..onEnd = ((_) => _onScaleEnd()),
            ),
          },
          child: ClipRect(
            child: ValueListenableBuilder(
              valueListenable: _transform,
              builder: (context, matrix, child) => Transform(transform: matrix, child: child),
              child: widget.child,
            ),
          ),
        ),
      );
    },
  );
}

/// Keeps following a pinch after the pages' swipe has taken the first finger: a second
/// finger landing a moment late still zooms instead of sliding the pages.
class _EagerScaleGestureRecognizer extends ScaleGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
