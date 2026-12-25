// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';

import '../../ui/palette.dart';
import '../../ui/tokens.dart';

typedef SwipeState = ({bool holdPages, bool dragging});

/// Followed from raw pointer events, not a drag recognizer: a recognizer claimed the first
/// finger as soon as it moved, and a pinch whose second finger landed a moment later never
/// reached the photo's zoom. Pointers take no part in that contest.
class ViewerSwipe extends StatefulWidget {
  const ViewerSwipe({
    super.key,
    required this.zoomed,
    required this.details,
    required this.onTap,
    required this.onClose,
    required this.onDetails,
    required this.onDetailsDrag,
    required this.onDetailsDragEnd,
    required this.onPinch,
    this.beside = 0,
    required this.pages,
    required this.overlay,
  });

  final bool zoomed;

  /// While the details show, a swipe down drags them rather than the photo, and a swipe up does
  /// nothing: the sheet comes down first, and only a second swipe closes the viewer.
  final bool details;
  final VoidCallback onTap;

  /// A swipe down went past [distance]: the page is left where the finger let go, so the
  /// photo flies back to the grid from there.
  final VoidCallback onClose;

  final VoidCallback onDetails;

  /// How far down the finger has gone while the details show.
  final ValueChanged<double> onDetailsDrag;

  /// [close] when the finger went past [distance].
  final void Function({required bool close}) onDetailsDragEnd;

  /// A second finger landed: the pages may have taken the first as a swipe sideways, and
  /// go back to the photo being zoomed.
  final VoidCallback onPinch;

  /// How much of the right of the window something beside the photo takes.
  final double beside;
  final Widget Function(BuildContext context, SwipeState state) pages;
  final Widget Function(BuildContext context, SwipeState state) overlay;

  static const double distance = 75;

  static const double _maxShrink = 0.2;

  @override
  State<ViewerSwipe> createState() => _ViewerSwipeState();
}

enum _Swipe { undecided, close, details, detailsDown }

class _ViewerSwipeState extends State<ViewerSwipe> {
  final _pointers = <int>{};

  Offset? _start;
  _Swipe _swipe = _Swipe.undecided;

  bool _pinching = false;

  double _drag = 0;

  void _onPointerDown(PointerDownEvent event) {
    _pointers.add(event.pointer);
    if (_pointers.length == 1) {
      _start = event.position;
      return;
    }
    _cancel(); // a second finger: it is a pinch
    if (!_pinching) setState(() => _pinching = true);
    widget.onPinch();
  }

  void _onPointerMove(PointerMoveEvent event) {
    final start = _start;
    if (start == null || widget.zoomed || _pointers.length != 1) return;
    final moved = event.position - start;
    if (_swipe == _Swipe.undecided) {
      if (moved.distance < kTouchSlop) return;
      if (moved.dy.abs() <= moved.dx.abs() || (widget.details && moved.dy < 0)) {
        _start = null;
        return;
      }
      setState(
        () => _swipe = switch (moved.dy > 0) {
          true when widget.details => _Swipe.detailsDown,
          true => _Swipe.close,
          false => _Swipe.details,
        },
      );
    }
    if (_swipe == _Swipe.detailsDown) {
      _drag = math.max(0, moved.dy);
      return widget.onDetailsDrag(_drag);
    }
    setState(() => _drag = moved.dy);
  }

  void _onPointerUp(PointerEvent event) {
    _pointers.remove(event.pointer);
    if (_pointers.isNotEmpty) return;
    if (_pinching) setState(() => _pinching = false);
    final swiping = _start != null && _swipe != _Swipe.undecided;
    _start = null;
    if (swiping) _end();
  }

  void _cancel() {
    _start = null;
    if (_swipe == _Swipe.undecided && _drag == 0) return;
    if (_swipe == _Swipe.detailsDown) widget.onDetailsDragEnd(close: false);
    setState(() {
      _swipe = _Swipe.undecided;
      _drag = 0;
    });
  }

  void _end() {
    final (swipe, drag) = (_swipe, _drag);
    if (swipe == _Swipe.detailsDown) {
      setState(() {
        _swipe = _Swipe.undecided;
        _drag = 0;
      });
      return widget.onDetailsDragEnd(close: drag > ViewerSwipe.distance);
    }
    if (swipe == _Swipe.close && drag > ViewerSwipe.distance) {
      _swipe = _Swipe.undecided;
      widget.onClose();
      return;
    }
    setState(() {
      _swipe = _Swipe.undecided;
      _drag = 0;
    });
    if (swipe == _Swipe.details && drag < -ViewerSwipe.distance) widget.onDetails();
  }

  @override
  Widget build(BuildContext context) {
    final state = (
      holdPages: _pinching || _swipe != _Swipe.undecided,
      dragging: _drag != 0 && _swipe != _Swipe.detailsDown,
    );
    final down = _swipe == _Swipe.close ? math.max(0.0, _drag) : 0.0;
    final shrink = (down / MediaQuery.sizeOf(context).height * 2).clamp(0.0, ViewerSwipe._maxShrink);
    // Released short, the page and the black behind it spring back; following the finger, they don't lag.
    final settle = _swipe == _Swipe.undecided ? Motion.normal : Duration.zero;
    Widget room(Widget child) => AnimatedPadding(
      duration: Motion.normal,
      curve: Motion.enter,
      padding: EdgeInsets.only(right: widget.beside),
      child: child,
    );
    return Stack(
      children: [
        Positioned.fill(
          child: AnimatedContainer(
            duration: settle,
            curve: Motion.standard,
            color: context.palette.mediaBackground.withValues(alpha: 1 - shrink / ViewerSwipe._maxShrink),
          ),
        ),
        room(
          Listener(
            onPointerDown: _onPointerDown,
            onPointerMove: _onPointerMove,
            onPointerUp: _onPointerUp,
            onPointerCancel: _onPointerUp,
            child: GestureDetector(
              onTap: widget.onTap,
              child: AnimatedContainer(
                duration: settle,
                curve: Motion.standard,
                transformAlignment: Alignment.center,
                transform: Matrix4.translationValues(0, down, 0)..scaleByDouble(1 - shrink, 1 - shrink, 1, 1),
                child: widget.pages(context, state),
              ),
            ),
          ),
        ),
        Positioned.fill(child: room(widget.overlay(context, state))),
      ],
    );
  }
}
