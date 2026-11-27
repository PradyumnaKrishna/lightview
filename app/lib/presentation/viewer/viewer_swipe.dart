// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';

import '../../ui/palette.dart';
import '../../ui/tokens.dart';

/// What a [ViewerSwipe] tells the page it wraps: whether the pages must hold still (two
/// fingers pinch, or one swipes down or up), and whether a swipe is being followed, which
/// hides the bars.
typedef SwipeState = ({bool holdPages, bool dragging});

/// The viewer's vertical swipes over its pages: down closes it, the page following the
/// finger and shrinking as the grid shows through behind; up opens the details. Neither
/// happens while [vertical] is off (a details sheet is up). A tap calls [onTap].
///
/// Swipes are followed from raw pointer events, not a drag recognizer: a recognizer
/// claimed the first finger as soon as it moved, and a pinch whose second finger landed a
/// moment later never reached the photo's zoom. Pointers take no part in that contest, so
/// the zoom always sees both fingers. While [zoomed], one finger pans the photo instead.
///
/// [pages] builds what is swiped; [overlay] builds what stays put above it (the bars).
class ViewerSwipe extends StatefulWidget {
  const ViewerSwipe({
    super.key,
    required this.zoomed,
    required this.vertical,
    required this.onTap,
    required this.onClose,
    required this.onDetails,
    required this.onPinch,
    required this.pages,
    required this.overlay,
  });

  final bool zoomed;
  final bool vertical;
  final VoidCallback onTap;

  /// A swipe down went past [distance]: the page is left where the finger let go, so the
  /// photo flies back to the grid from there.
  final VoidCallback onClose;

  /// A swipe up went past [distance].
  final VoidCallback onDetails;

  /// A second finger landed: the pages may have taken the first as a swipe sideways, and
  /// go back to the photo being zoomed.
  final VoidCallback onPinch;
  final Widget Function(BuildContext context, SwipeState state) pages;
  final Widget Function(BuildContext context, SwipeState state) overlay;

  /// How far a vertical swipe goes before it closes the viewer or opens the details.
  static const double distance = 75;

  /// The most a page pulled down shrinks by: a fifth.
  static const double _maxShrink = 0.2;

  @override
  State<ViewerSwipe> createState() => _ViewerSwipeState();
}

enum _Swipe { undecided, close, details }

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
    if (start == null || widget.zoomed || !widget.vertical || _pointers.length != 1) return;
    final moved = event.position - start;
    if (_swipe == _Swipe.undecided) {
      if (moved.distance < kTouchSlop) return;
      if (moved.dy.abs() <= moved.dx.abs()) {
        _start = null;
        return;
      }
      _swipe = moved.dy > 0 ? _Swipe.close : _Swipe.details;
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
    setState(() {
      _swipe = _Swipe.undecided;
      _drag = 0;
    });
  }

  void _end() {
    final (swipe, drag) = (_swipe, _drag);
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
    final state = (holdPages: _pinching || _swipe != _Swipe.undecided, dragging: _drag != 0);
    final down = _swipe == _Swipe.close ? math.max(0.0, _drag) : 0.0;
    final shrink = (down / MediaQuery.sizeOf(context).height * 2).clamp(0.0, ViewerSwipe._maxShrink);
    // Released short, the page and the black behind it spring back; following the finger, they don't lag.
    final settle = _swipe == _Swipe.undecided ? Motion.normal : Duration.zero;
    return Stack(
      children: [
        Positioned.fill(
          child: AnimatedContainer(
            duration: settle,
            curve: Motion.standard,
            color: context.palette.mediaBackground.withValues(alpha: 1 - shrink / ViewerSwipe._maxShrink),
          ),
        ),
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
              // Pulled down, the page follows the finger and shrinks.
              transform: Matrix4.translationValues(0, down, 0)..scaleByDouble(1 - shrink, 1 - shrink, 1, 1),
              child: widget.pages(context, state),
            ),
          ),
        ),
        Positioned.fill(child: widget.overlay(context, state)),
      ],
    );
  }
}
