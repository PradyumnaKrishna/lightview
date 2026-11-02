// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

/// Hands out turns to decode grid thumbnails, [parallel] at a time: tiles on screen
/// first, top to bottom, then those off screen nearest it, so the grid fills in from
/// the top, instead of every tile decoding at once and the ones
/// in view waiting behind rows off screen.
///
/// A tile asks with its position in the grid ([request]) and gives its turn back with
/// [ThumbnailTurn.end] once its first frame shows, or when it goes away (scrolled off,
/// or the grid moving again), so a new fling drops what it no longer needs.
class ThumbnailQueue {
  ThumbnailQueue({this.parallel = 4});

  final int parallel;

  /// Positions on screen, [first] up to [end]; the grid sets it as it rests.
  ({int first, int end}) visible = (first: 0, end: 0);

  final _waiting = <ThumbnailTurn>[];
  var _running = 0;
  var _choosing = false;

  /// Queues a decode for the tile at [order]; [start] runs when its turn comes.
  ThumbnailTurn request(int order, void Function() start) {
    final turn = ThumbnailTurn._(this, order, start);
    _waiting.add(turn);
    // Chosen once the frame's tiles have all asked, so the order holds across them.
    if (!_choosing) {
      _choosing = true;
      scheduleMicrotask(_next);
    }
    return turn;
  }

  /// On screen by position, then off screen by distance from it.
  int _rank(int order) {
    final (:first, :end) = visible;
    if (order >= first && order < end) return order - first;
    return (1 << 30) + (order < first ? first - order : order - end);
  }

  void _next() {
    _choosing = false;
    while (_running < parallel && _waiting.isNotEmpty) {
      final turn = _waiting.reduce((a, b) => _rank(a.order) <= _rank(b.order) ? a : b);
      _waiting.remove(turn);
      _running++;
      turn._running = true;
      turn._start();
    }
  }
}

/// One tile's place in a [ThumbnailQueue].
class ThumbnailTurn {
  ThumbnailTurn._(this._queue, this.order, this._start);

  final ThumbnailQueue _queue;
  final int order;
  final void Function() _start;
  var _running = false;
  var _ended = false;

  /// Gives the turn back: the thumbnail showed, or is no longer wanted.
  void end() {
    if (_ended) return;
    _ended = true;
    if (_running) {
      _queue._running--;
      _queue._next();
    } else {
      _queue._waiting.remove(this);
    }
  }
}
