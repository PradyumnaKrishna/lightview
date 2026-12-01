// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:clock/clock.dart';
import 'package:flutter_riverpod/misc.dart' show Override;

import '../../domain/models/activity.dart';
import '../../domain/models/album.dart';
import '../../domain/models/backup.dart';
import '../../domain/models/drive_folders.dart';
import '../../domain/models/export.dart';
import '../../domain/models/health.dart';
import '../../domain/models/item_details.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../domain/models/storage_use.dart';
import '../../domain/models/sync.dart';
import '../../domain/models/viewer_item.dart';
import '../../providers/engine_providers.dart';
import 'clients.dart';
import 'fake_people.dart';
import 'fake_smart_features.dart';

/// Days and capture times are wall-clock values held in UTC fields, so no time zone or
/// daylight-saving change can move an item to another day.
class FakeEngine
    implements
        LibraryClient,
        ViewerClient,
        ChoicesClient,
        SettingsClient,
        SourcesClient,
        HealthClient,
        DeviceClient,
        BackupClient,
        SyncClient {
  /// Puts this fake in place of every client, as tests and ENGINE=fake do.
  List<Override> get overrides => [
    libraryClientProvider.overrideWithValue(this),
    viewerClientProvider.overrideWithValue(this),
    choicesClientProvider.overrideWithValue(this),
    settingsClientProvider.overrideWithValue(this),
    sourcesClientProvider.overrideWithValue(this),
    healthClientProvider.overrideWithValue(this),
    deviceClientProvider.overrideWithValue(this),
    backupClientProvider.overrideWithValue(this),
    syncClientProvider.overrideWithValue(this),
    smartFeaturesClientProvider.overrideWithValue(smartFeatures),
    peopleClientProvider.overrideWithValue(people),
  ];

  /// Smart features, faked on their own.
  final FakeSmartFeatures smartFeatures;

  /// People in the fake library's items, faked on their own: [namedPeople] of them named.
  late final FakePeople people = FakePeople(
    [for (final f in _items) f.item.id],
    named: namedPeople,
    onChanged: _libraryChanged,
  );
  final int namedPeople;

  FakeEngine({
    this.itemCount = 15600,
    DateTime? newest,
    int seed = 7,
    this.auth = AuthOutcome.passed,
    bool signedIn = true,
    FakeSmartFeatures? smartFeatures,
    this.namedPeople = 6,
  }) : smartFeatures = smartFeatures ?? FakeSmartFeatures(),
       _account = signedIn ? 'user@example.com' : null,
       _crypt = itemCount > 0 ? 'gcrypt:Library' : null {
    if (!signedIn) _status = const LibraryStatus(state: SyncState.signedOut);
    final random = Random(seed);
    var left = itemCount;
    for (
      var day = newest ?? DateTime.utc(2026, 10, 31);
      left > 0;
      day = DateTime.utc(day.year, day.month, day.day - 1)
    ) {
      if (random.nextDouble() > 0.45) continue;
      final count = min(left, random.nextDouble() < 0.1 ? 20 + random.nextInt(60) : 1 + random.nextInt(8));
      for (var i = 0; i < count; i++) {
        _items.add(_item(day, i, count));
      }
      left -= count;
    }
    if (itemCount > 0) {
      final videos = _items.where((f) => f.item.kind == MediaKind.video).length;
      _folders.add((
        id: 1,
        name: 'Library',
        encryption: Encryption.crypt,
        photos: itemCount - videos,
        videos: videos,
        missing: 3,
        unreadable: 0,
        awaitingDetails: 0,
        scan: ScanComplete(DateTime.now().subtract(const Duration(hours: 3)), added: 4, changed: 0, missing: 0),
      ));
    }
  }

  final int itemCount;

  /// What asking for the credential gives: for tests.
  AuthOutcome auth;

  /// As the engine's Keystore entry, the recovery key's text is kept only within two minutes
  /// of this; tests move time with the test clock.
  DateTime? _unlockedAt;

  /// Always on a phone with no screen lock, which has nothing to bind the key to.
  bool get _unlocked => switch (_unlockedAt) {
    _ when auth == AuthOutcome.unavailable => true,
    final at? => clock.now().difference(at) < const Duration(minutes: 2),
    null => false,
  };

  int _secureScreens = 0;

  /// Whether screenshots are blocked now, for tests.
  bool get secureScreen => _secureScreens > 0;

  /// Every item, newest first.
  final List<_Fake> _items = [];
  final Map<Scope, List<LibraryDay>> _days = {};

  final List<({String id, String name, String? cover})> _albums = [
    for (final name in ['Goa', 'Family', 'Pets', 'Best of 2024']) (id: name, name: name, cover: null),
  ];
  var _created = 0;

  /// Which items [scope] holds.
  bool Function(_Fake) _filter(Scope scope) => switch (scope.kind) {
    ScopeKind.timeline => (f) => !f.hidden && !f.archived,
    ScopeKind.favorites => (f) => !f.hidden && f.item.isFavorite,
    ScopeKind.archived => (f) => !f.hidden && f.archived,
    ScopeKind.hidden => (f) => f.hidden,
    ScopeKind.album => (f) => !f.hidden && f.albums.contains(scope.key),
    // Keyed "id:path", as the engine's; the fake's one tree is library folder 1's.
    ScopeKind.folder => (f) => !f.hidden && '1:${f.folder}' == scope.key,
    ScopeKind.search => _matcher(SearchQuery.decode(scope.key!)),
    ScopeKind.person => (f) => !f.hidden && people.holds(scope.key!, f.item.id),
  };

  /// The search rules: every word somewhere in the name, folder,
  /// camera, place or album names; every filter; never hidden, archived included.
  bool Function(_Fake) _matcher(SearchQuery query) {
    final terms = query.words.toLowerCase().split(RegExp(r'\s+')).where((w) => w.isNotEmpty).toList();
    return (f) {
      if (f.hidden) return false;
      if (query.place != null && f.place != query.place) return false;
      if (query.camera != null && f.camera != query.camera) return false;
      final day = _dayOf(f.item);
      if (query.from != null && day.isBefore(query.from!)) return false;
      if (query.until != null && !day.isBefore(query.until!)) return false;
      if (query.types.isNotEmpty && !query.types.any(f.types.contains)) return false;
      if (!query.people.every((p) => people.holds(p, f.item.id))) return false;
      if (terms.isEmpty) return true;
      final text = [f.name, f.folder, f.camera, f.place, ...f.albums].join(' ').toLowerCase();
      return terms.every(text.contains);
    };
  }

  AppSettings _settings = const AppSettings(
    dailyLimit: DailyLimit.oneGb,
    onMobile: {DataKind.opened, DataKind.check},
    previewsWhileChargingOnly: false,
    backupsWhileChargingOnly: false,
    previewScope: PreviewScope.all,
    pause: Running(),
    workInForeground: true,
    originalCacheBytes: AppSettings.gb,
    groupByDate: true,
    syncBackup: BackupLevel.data,
  );
  final _settingsChanges = StreamController<AppSettings>.broadcast();
  LibraryStatus _status = LibraryStatus(
    state: SyncState.upToDate,
    lastCheck: DateTime.now().subtract(const Duration(hours: 3)),
    nextCheck: DateTime.now().add(const Duration(hours: 21)),
    usedTodayBytes: 2100000000,
    previewsLeft: 0,
  );
  final _statusChanges = StreamController<LibraryStatus>.broadcast();

  void setStatus(LibraryStatus status) => _statusChanges.add(_status = status);

  int _originalCache = 640000000;
  static const _analysisBytes = 30000000;

  /// What [repair] was last asked to run, for tests.
  Set<String> repaired = const {};

  @override
  Stream<LibraryStatus> status() async* {
    yield _withNeeds(_status);
    yield* _statusChanges.stream.map(_withNeeds);
  }

  LibraryStatus _withNeeds(LibraryStatus s) => LibraryStatus(
    state: s.state,
    detailsLeft: s.detailsLeft,
    previewsLeft: s.previewsLeft,
    thumbnailsLeft: s.thumbnailsLeft,
    tilesWaiting: s.tilesWaiting,
    lastCheck: s.lastCheck,
    nextCheck: s.nextCheck,
    usedTodayBytes: s.usedTodayBytes,
    waitingFor: s.waitingFor,
    needsOwner: (_ignoredChecks.contains(CheckKind.batteryExempt) ? 0 : 1) + heldSweeps.length + unlisted.length,
    libraryGeneration: s.libraryGeneration,
    peopleGeneration: s.peopleGeneration,
    running: s.running,
    stages: s.stages,
    network: s.network,
  );

  @override
  Stream<AppSettings> settings() async* {
    yield _settings;
    yield* _settingsChanges.stream;
  }

  @override
  Future<void> updateSettings(SettingChange change) async {
    final s = _settings;
    _settings = AppSettings(
      dailyLimit: change is SetDailyLimit ? change.limit : s.dailyLimit,
      onMobile: switch (change) {
        SetOnMobile(:final kind, on: true) => {...s.onMobile, kind},
        SetOnMobile(:final kind, on: false) => s.onMobile.difference({kind}),
        _ => s.onMobile,
      },
      previewsWhileChargingOnly: change is SetPreviewsWhileChargingOnly ? change.on : s.previewsWhileChargingOnly,
      backupsWhileChargingOnly: change is SetBackupsWhileChargingOnly ? change.on : s.backupsWhileChargingOnly,
      previewScope: change is SetPreviewScope ? change.scope : s.previewScope,
      pause: change is SetPause ? change.pause : s.pause,
      workInForeground: s.workInForeground,
      originalCacheBytes: change is SetOriginalCache ? change.bytes : s.originalCacheBytes,
      groupByDate: change is SetGroupByDate ? change.on : s.groupByDate,
      timelineColumns: change is SetTimelineColumns ? change.columns : s.timelineColumns,
      syncBackup: change is SetSyncBackup ? change.level : s.syncBackup,
      backupEvery: s.backupEvery,
      analysisWhileChargingOnly: change is SetAnalysisWhileChargingOnly ? change.on : s.analysisWhileChargingOnly,
    );
    _settingsChanges.add(_settings);
  }

  final mobileConsent = <NowAction, Set<DataKind>>{};

  @override
  Future<Set<DataKind>> mobileConsentNeeded(NowAction action) async => mobileConsent[action] ?? const {};

  @override
  Future<Outcome<void>> checkNow({bool onMobileData = false}) async {
    setStatus(
      LibraryStatus(state: SyncState.checking, lastCheck: _status.lastCheck, usedTodayBytes: _status.usedTodayBytes),
    );
    return const Done(null);
  }

  @override
  Future<List<PreviewEstimate>> previewEstimates() async {
    final visible = _items.where((f) => !f.hidden).toList();
    final lastYear = DateTime.utc(visible.first.item.capturedAt.year - 1, visible.first.item.capturedAt.month);
    final recent = visible.where((f) => !f.item.capturedAt.isBefore(lastYear)).length;
    return [
      (
        scope: PreviewScope.all,
        toDownload: 312,
        downloadBytes: 1400000000,
        days: 1,
        onPhoneBytes: visible.length * 300000,
      ),
      (scope: PreviewScope.lastYear, toDownload: 0, downloadBytes: 0, days: 0, onPhoneBytes: recent * 300000),
      (scope: PreviewScope.openedOnly, toDownload: 0, downloadBytes: 0, days: 0, onPhoneBytes: 31000000),
    ];
  }

  /// Each Download previews now's `onMobileData`, for tests.
  final previewsNowOnMobileData = <bool>[];

  @override
  Future<Outcome<void>> downloadPreviewsNow({bool onMobileData = false}) async {
    previewsNowOnMobileData.add(onMobileData);
    setStatus(
      LibraryStatus(
        state: SyncState.downloadingPreviews,
        previewsLeft: 312,
        lastCheck: _status.lastCheck,
        usedTodayBytes: _status.usedTodayBytes,
      ),
    );
    return const Done(null);
  }

  @override
  Future<StorageUse> storage() async => {
    StoragePart.previews: 1800000000,
    StoragePart.thumbnails: 200000000,
    StoragePart.details: 1100000000,
    StoragePart.models: Feature.values.fold(0, (sum, f) => sum + smartFeatures.bytesOnPhone(f)),
    StoragePart.analysis: Feature.values.any((f) => smartFeatures.bytesOnPhone(f) > 0) ? _analysisBytes : 0,
    StoragePart.catalog: 42000000,
    StoragePart.originalCache: _originalCache,
    StoragePart.other: 3000000,
  };

  @override
  Future<int> clearOriginalCache() async {
    final freed = _originalCache;
    _originalCache = 0;
    return freed;
  }

  @override
  Future<String> appVersion() async => '1.0.0 (1)';

  /// The preface of every diagnostics share asked for, for tests.
  final List<String> sharedDiagnostics = [];

  @override
  Future<void> shareDiagnostics(String preface) async => sharedDiagnostics.add(preface);

  String? _account;
  String? _crypt;
  final List<LibraryFolder> _folders = [];

  /// What signing in and importing a config give, for tests.
  SignIn signInGives = const SignedIn('user@example.com');
  CryptImport importGives = const CryptImported('gcrypt:Library');

  static final Map<String, List<PickableFolder>> _drive = {
    'root': [(id: 'lib', name: 'Library'), (id: 'backups', name: 'Backups'), (id: 'docs', name: 'Documents')],
    'backups': const [],
    'docs': const [],
    'lib': [for (var y = 2026; y >= 2017; y--) (id: 'lib/$y', name: '$y')],
    for (var y = 2026; y >= 2017; y--) 'lib/$y': [for (final m in _monthNames) (id: 'lib/$y/$m', name: m)],
  };

  @override
  Future<String?> account() async => _account;

  @override
  Future<SignIn> signIn() async {
    if (signInGives case SignedIn(:final email)) {
      _account = email;
      setStatus(LibraryStatus(state: SyncState.upToDate, lastCheck: _status.lastCheck));
    }
    return signInGives;
  }

  @override
  Future<void> signOut() async {
    _account = null;
    setStatus(LibraryStatus(state: SyncState.signedOut, lastCheck: _status.lastCheck));
  }

  @override
  Future<String?> cryptRemote() async => _crypt;

  /// How many times a config was imported, for tests.
  int cryptImports = 0;

  @override
  Future<CryptImport> importCrypt() async {
    cryptImports++;
    if (importGives case CryptImported(:final remote)) _crypt = remote;
    return importGives;
  }

  @override
  Future<Browse> browseTop(Encryption encryption) async => switch (encryption) {
    Encryption.plain => _at('root'),
    Encryption.crypt when _crypt == null => const BrowseNoConfig(),
    Encryption.crypt => _at('lib'),
  };

  @override
  Future<Browse> browse(String id, Encryption encryption) async => _at(id);

  @override
  Future<Browse> browseLink(String link, Encryption encryption) async {
    final id = Uri.tryParse(link)?.pathSegments.lastOrNull;
    return id != null && _drive.containsKey(id) ? _at(id) : const BrowseNotFound();
  }

  /// Folder [id] as browsing finds it, named by its last path part; My Drive at the root.
  static Browse _at(String id) => BrowseAt(id, switch (id) {
    'root' => 'My Drive',
    'lib' => 'Library',
    _ => id.split('/').last,
  }, _drive[id] ?? const []);

  @override
  Future<AddFolderResult> addFolder(PickableFolder folder, Encryption encryption) async {
    final existing = _folders.where((f) => f.name == folder.name).firstOrNull;
    if (existing != null) return FolderAlreadyAdded(existing.id);
    final id = _folders.fold(0, (top, f) => max(top, f.id)) + 1;
    _folders.add((
      id: id,
      name: folder.name,
      encryption: encryption,
      photos: 0,
      videos: 0,
      missing: 0,
      unreadable: 0,
      awaitingDetails: 0,
      scan: const ScanListing(0),
    ));
    return FolderAdded(id);
  }

  @override
  Future<AddFolderResult> reconnectFolder(int sourceId, PickableFolder folder, Encryption encryption) async =>
      FolderAdded(sourceId);

  @override
  Future<List<LibraryFolder>> libraryFolders() async => List.unmodifiable(_folders);

  /// Puts library folder [id] in [scan], with [awaitingDetails] files still to read: for tests.
  void setFolderScan(int id, ScanState scan, {int awaitingDetails = 0}) {
    final i = _folders.indexWhere((f) => f.id == id);
    final f = _folders[i];
    _folders[i] = (
      id: f.id,
      name: f.name,
      encryption: f.encryption,
      photos: f.photos,
      videos: f.videos,
      missing: f.missing,
      unreadable: f.unreadable,
      awaitingDetails: awaitingDetails,
      scan: scan,
    );
  }

  @override
  Future<RenameFolderResult> renameFolder(int id, String name) async {
    final i = _folders.indexWhere((f) => f.id == id);
    if (i < 0) return RenameFolderResult.notFound;
    if (name.trim().isEmpty || name.trim().length > 100) return RenameFolderResult.invalidName;
    final f = _folders[i];
    _folders[i] = (
      id: f.id,
      name: name.trim(),
      encryption: f.encryption,
      photos: f.photos,
      videos: f.videos,
      missing: f.missing,
      unreadable: f.unreadable,
      awaitingDetails: f.awaitingDetails,
      scan: f.scan,
    );
    return RenameFolderResult.renamed;
  }

  final Map<int, Set<String>> hiddenSubfolders = {};

  /// Folders hidden on every device, by library folder, as paths; tests may read it.
  final Map<int, Set<String>> hiddenEverywhere = {};

  final List<LibraryOnlyFolder> notShown = [];

  /// Whether the crypt config imported here opens the library's encrypted folders, for tests.
  bool cryptFits = true;

  @override
  Future<List<LibraryOnlyFolder>> notShownFolders() async => List.unmodifiable(notShown);

  @override
  Future<ShowFolderResult> showFolder(String key) async {
    final folder = notShown.where((f) => f.key == key).firstOrNull;
    if (folder == null) return ShowFolderResult.notFound;
    if (folder.encryption == Encryption.crypt && _crypt == null) return ShowFolderResult.needsConfig;
    if (folder.encryption == Encryption.crypt && !cryptFits) return ShowFolderResult.configDoesNotFit;
    notShown.remove(folder);
    _folders.add((
      id: _folders.fold(0, (top, f) => max(top, f.id)) + 1,
      name: folder.name,
      encryption: folder.encryption,
      photos: 0,
      videos: 0,
      missing: 0,
      unreadable: 0,
      awaitingDetails: 0,
      // Read at once: a listing's bar would keep tests from settling.
      scan: ScanComplete(DateTime.now(), added: 0, changed: 0, missing: 0),
    ));
    return ShowFolderResult.shown;
  }

  final Map<String, List<_Fake>> _inHiddenFolders = {};

  @override
  Future<List<Subfolder>> subfolders(int folderId, String path) async {
    if (folderId != 1) return const [];
    final prefix = path.isEmpty ? '' : '$path/';
    final own = <String, ({int photos, int videos})>{};
    final inside = <String, Set<String>>{};
    for (final f in [..._items, ..._inHiddenFolders.values.expand((away) => away)]) {
      if (!f.folder.startsWith(prefix)) continue;
      final rest = f.folder.substring(prefix.length);
      final name = rest.split('/').first;
      final counts = own[name] ?? (photos: 0, videos: 0);
      if (rest != name) {
        inside.putIfAbsent(name, () => {}).add(rest.split('/')[1]);
        own[name] = counts;
      } else if (f.item.kind == MediaKind.video) {
        own[name] = (photos: counts.photos, videos: counts.videos + 1);
      } else {
        own[name] = (photos: counts.photos + 1, videos: counts.videos);
      }
    }
    final hidden = hiddenSubfolders[folderId] ?? const {};
    final everywhere = hiddenEverywhere[folderId] ?? const {};
    bool hides(String path) => hidden.contains(path) || everywhere.contains(path);
    return [
      for (final name in own.keys.toList()..sort())
        (
          name: name,
          path: '$prefix$name',
          photos: own[name]!.photos,
          videos: own[name]!.videos,
          folders: inside[name]?.length ?? 0,
          shown: !hides('$prefix$name'),
          everywhere: everywhere.contains('$prefix$name'),
          byId: true,
          hiddenBelow: [...hidden, ...everywhere].any((h) => h.startsWith('$prefix$name/')),
        ),
    ];
  }

  /// Subfolder paths gone from Drive since they were listed, for tests.
  final goneSubfolders = <String>{};

  @override
  Future<ShowSubfolderResult> showSubfolder(
    int folderId,
    String path, {
    required bool shown,
    bool everywhere = false,
  }) async {
    if (!_folders.any((f) => f.id == folderId)) return ShowSubfolderResult.notFound;
    if (goneSubfolders.contains(path)) return ShowSubfolderResult.noSuchSubfolder;
    final hidden = hiddenSubfolders.putIfAbsent(folderId, () => {});
    final hiddenAll = hiddenEverywhere.putIfAbsent(folderId, () => {});
    final wasHidden = hidden.contains(path) || hiddenAll.contains(path);
    if (shown) {
      hidden.remove(path);
      hiddenAll.remove(path);
    } else {
      (everywhere ? hiddenAll : hidden).add(path);
    }
    if (folderId != 1 || shown != wasHidden) return ShowSubfolderResult.done;
    if (shown) {
      _items
        ..addAll(_inHiddenFolders.remove(path) ?? const [])
        ..sort(
          (a, b) => switch (b.item.capturedAt.compareTo(a.item.capturedAt)) {
            0 => a.item.id.compareTo(b.item.id),
            final order => order,
          },
        );
    } else {
      _inHiddenFolders[path] = [..._items.where((f) => f.folder == path)];
      _items.removeWhere((f) => f.folder == path);
    }
    final i = _folders.indexWhere((f) => f.id == folderId);
    if (i >= 0) {
      final f = _folders[i];
      final videos = _items.where((f) => f.item.kind == MediaKind.video).length;
      _folders[i] = (
        id: f.id,
        name: f.name,
        encryption: f.encryption,
        photos: _items.length - videos,
        videos: videos,
        missing: f.missing,
        unreadable: f.unreadable,
        awaitingDetails: f.awaitingDetails,
        scan: f.scan,
      );
    }
    _libraryChanged();
    return ShowSubfolderResult.done;
  }

  @override
  Future<RemoveFolderResult> removeFolder(int id, {required bool fromLibrary}) async {
    final folder = _folders.where((f) => f.id == id).firstOrNull;
    if (folder == null) return RemoveFolderResult.notFound;
    _folders.remove(folder);
    if (!fromLibrary) notShown.add((key: 'drive:$id', name: folder.name, encryption: folder.encryption));
    return RemoveFolderResult.removed;
  }

  /// Library health's state, changed by the user's answers; tests may read it.
  final Set<CheckKind> _ignoredChecks = {};
  final Map<int, int> heldSweeps = {1: 3};
  final Set<String> unlisted = {'2017/Old phone'};
  final Set<String> _ignoredFiles = {};

  late final Map<ProblemGroup, List<_Fake>> _problems = {
    for (final (i, group) in ProblemGroup.values.indexed)
      if (group != ProblemGroup.ignored)
        group: [
          for (final (j, f) in _items.indexed)
            if (j % 97 == i * 7 + 1) f,
        ].take(6 - i).toList(),
  };

  List<_Fake> _inGroup(ProblemGroup group) => group == ProblemGroup.ignored
      ? [for (final list in _problems.values) ...list.where((f) => _ignoredFiles.contains(f.item.id))]
      : _problems[group]!.where((f) => !_ignoredFiles.contains(f.item.id)).toList();

  final Map<CheckKind, ({Severity severity, CheckFacts? facts, CheckAction? action})> checkStates = {};

  ({Severity severity, CheckFacts? facts, CheckAction? action}) _check(CheckKind kind) {
    final now = DateTime.now();
    return checkStates[kind] ??
        switch (kind) {
          CheckKind.listing => (
            severity: Severity.fine,
            facts: ListingFacts([
              for (final f in _folders) (name: f.name, finishedAt: now.subtract(const Duration(hours: 5))),
            ]),
            action: null,
          ),
          CheckKind.details => (severity: Severity.fine, facts: const DetailsFacts(), action: null),
          CheckKind.lastRun => (
            severity: Severity.fine,
            facts: LastRunFacts(now.subtract(const Duration(hours: 2))),
            action: null,
          ),
          CheckKind.batteryExempt => (severity: Severity.needsYou, facts: null, action: CheckAction.allow),
          CheckKind.standbyBucket => (
            severity: Severity.fine,
            facts: const StandbyFacts(StandbyBucket.active),
            action: null,
          ),
          CheckKind.samsungSleeping => (severity: Severity.unknown, facts: null, action: null),
          CheckKind.storage => (
            severity: Severity.fine,
            facts: const StorageFacts(freeBytes: 24000000000, floorBytes: 500000000),
            action: null,
          ),
          _ => (severity: Severity.fine, facts: null, action: null),
        };
  }

  @override
  Future<HealthReport> health() async => HealthReport(
    checks: [
      for (final kind in CheckKind.values.where((k) => k != CheckKind.other))
        if (_check(kind) case (:final severity, :final facts, :final action))
          (
            kind: kind,
            label: kind.name,
            severity: severity,
            ignored: _ignoredChecks.contains(kind),
            facts: facts,
            action: action,
          ),
    ],
    heldSweeps: [
      for (final e in heldSweeps.entries)
        (folderId: e.key, name: _folders.where((f) => f.id == e.key).firstOrNull?.name ?? '', missing: e.value),
    ],
    unlisted: [for (final path in unlisted) (folderId: 1, path: path, cause: Cause.noPermission)],
    gone: (files: _gone.length, hidden: 0),
    groups: {
      for (final g in ProblemGroup.values)
        g: () {
          final files = _inGroup(g);
          final hidden = files.where((f) => f.hidden).length;
          return (files: files.length - hidden, hidden: hidden);
        }(),
    },
  );

  final List<GoneFile> _gone = [
    for (final (i, name) in ['IMG_0412.jpg', 'IMG_0413.jpg', 'VID_0414.mp4'].indexed)
      (id: i + 1, name: name, folder: '2019/Trip', bytes: 3200000, since: DateTime(2026, 10, 2)),
  ];

  @override
  Future<({List<GoneFile> files, int hidden})> gone({int? folderId}) async =>
      (files: folderId == null || folderId == 1 ? [..._gone] : const <GoneFile>[], hidden: 0);

  @override
  Future<GoneDeletion> deleteGone(Set<int> ids) async {
    final before = _gone.length;
    _gone.removeWhere((f) => ids.contains(f.id));
    // Folder 1 holds every gone file, so its count follows what is left.
    final i = _folders.indexWhere((f) => f.id == 1);
    if (i >= 0) {
      final f = _folders[i];
      _folders[i] = (
        id: f.id,
        name: f.name,
        encryption: f.encryption,
        photos: f.photos,
        videos: f.videos,
        missing: _gone.length,
        unreadable: f.unreadable,
        awaitingDetails: f.awaitingDetails,
        scan: f.scan,
      );
    }
    return (outcome: GoneDeletionOutcome.deleted, deleted: before - _gone.length);
  }

  @override
  Future<List<ProblemFile>> problems(ProblemGroup group) async {
    final now = DateTime.now();
    return [
      for (final f in _inGroup(group).where((f) => !f.hidden))
        (
          id: f.item.id,
          name: f.name,
          folder: f.folder,
          bytes: f.bytes,
          kind: switch (group) {
            ProblemGroup.unreadable => ProblemKind.unreadable,
            ProblemGroup.noPreview => ProblemKind.undecodable,
            ProblemGroup.setAside => ProblemKind.setAside,
            ProblemGroup.waiting || ProblemGroup.ignored => ProblemKind.waiting,
          },
          stage: group == ProblemGroup.noPreview ? ProblemStage.preview : ProblemStage.details,
          failure: ProblemFailure.other,
          cause: Cause.offline,
          detail: 'HTTP 403 rateLimitExceeded on range 0-65535',
          attempts: 2,
          maxAttempts: 6,
          lastTry: now.subtract(const Duration(hours: 1)),
          nextTry: now.add(const Duration(hours: 2)),
        ),
    ];
  }

  @override
  Future<int> retryProblems(ProblemGroup group, {Set<String>? ids}) async {
    final retried = _inGroup(group).where((f) => ids == null || ids.contains(f.item.id)).toSet();
    _problems[group]!.removeWhere(retried.contains);
    return retried.length;
  }

  @override
  Future<void> ignoreProblems(ProblemGroup group, {Set<String>? ids, bool ignored = true}) async {
    for (final f in _inGroup(group).where((f) => ids == null || ids.contains(f.item.id))) {
      ignored ? _ignoredFiles.add(f.item.id) : _ignoredFiles.remove(f.item.id);
    }
  }

  @override
  Future<int> resolveHeldSweep(int folderId, {required bool hide}) async {
    final missing = heldSweeps.remove(folderId) ?? 0;
    _statusChanges.add(_status);
    return hide ? missing : 0;
  }

  @override
  Future<Outcome<void>> indexFolder(int folderId, {bool onMobileData = false}) async {
    unlisted.clear();
    _statusChanges.add(_status);
    return const Done(null);
  }

  @override
  Future<Outcome<void>> fixCheck(CheckKind kind, {bool onMobileData = false}) async => const Done(null);

  @override
  Future<void> ignoreCheck(CheckKind kind, {required bool ignored}) async {
    ignored ? _ignoredChecks.add(kind) : _ignoredChecks.remove(kind);
    _statusChanges.add(_status);
  }

  @override
  Stream<ActivitySnapshot> activity() {
    final started = DateTime.now();
    final recent = <WorkDone>[
      (name: 'IMG_1199.HEIC', result: WorkResult.done, at: started, why: null),
      (name: 'VID_0042.mp4', result: WorkResult.failed, at: started, why: WorkWhy.offline),
    ];
    var tick = 0;
    ActivitySnapshot next() {
      final file = tick ~/ 12;
      final snapshot = (
        now: _status.state == SyncState.upToDate
            ? const <WorkNow>[]
            : <WorkNow>[
                (
                  stage: WorkStage.downloadingPreview,
                  itemId: null,
                  name: 'IMG_${1203 + file}.HEIC',
                  bytes: (tick % 12) * 400000,
                  total: 4600000,
                  started: started.add(Duration(seconds: 6 * file)),
                ),
              ],
        recent: recent,
        slowedUntil: null,
      );
      tick++;
      return snapshot;
    }

    Timer? clock;
    late final StreamController<ActivitySnapshot> pushes;
    pushes = StreamController(
      onListen: () {
        pushes.add(next());
        clock = Timer.periodic(const Duration(milliseconds: 500), (_) => pushes.add(next()));
      },
      onCancel: () => clock?.cancel(),
    );
    return pushes.stream;
  }

  /// What the backup and restore calls give, for tests.
  RestoreFile restoreFile = BackupFile(
    made: DateTime(2026, 10, 1),
    bytes: 1400000000,
    level: BackupLevel.details,
    device: 'Pixel 9a',
    appVersion: '0.5.0',
    folders: const ['Library'],
    choices: 1204,
    contents: 15700,
  );
  Outcome<PickedFile> picked = const Done((uri: 'content://fake/backup.lvbackup', name: 'lightview-backup.lvbackup'));

  /// Whether a restore was merged, for tests.
  bool restored = false;

  /// The passphrase kept, for tests; null until set.
  String? keptPassphrase;

  bool knowsPassphrase = true;

  @override
  Future<bool> hasPassphrase() async => keptPassphrase != null;

  @override
  Future<bool> passphraseKnown() async => keptPassphrase != null && knowsPassphrase;

  @override
  Future<PassphraseRead> passphrase() async => switch (keptPassphrase) {
    final text? when knowsPassphrase => _unlocked ? PassphraseShown(text) : const PassphraseLocked(),
    _ => const PassphraseUnknown(),
  };

  String? _offered;

  @override
  Future<String> newPassphrase() async => _offered = 'K7M29QXAH4TB0WZ1R8CDNP3E';

  @override
  Future<bool> setPassphrase() async {
    final passphrase = _offered;
    if (passphrase == null) return knowsPassphrase && keptPassphrase != null;
    _offered = null;
    keptPassphrase = passphrase;
    // The key is set either way; its text only within the unlock window.
    knowsPassphrase = _unlocked;
    if (choiceSync.on) libraryPassphrase = passphrase;
    return knowsPassphrase;
  }

  @override
  Future<Map<BackupLevel, int>> backupSizes() async => {
    BackupLevel.data: 180000,
    BackupLevel.details: 1400000000,
    BackupLevel.complete: 3200000000,
  };

  /// Whether the last backup was encrypted, for tests; null before any.
  bool? encrypted;

  @override
  Stream<BackupEvent> backUp(BackupLevel level, {required bool encrypt}) async* {
    encrypted = encrypt;
    // As the engine: an encrypted backup needs a kept passphrase before anything is written.
    if (encrypt && keptPassphrase == null) {
      yield const BackupNeedsPassphrase();
      return;
    }
    const total = 2000;
    for (var done = 0; done < total; done += total ~/ 4) {
      yield BackupWriting(done, total);
    }
    yield backupEnd;
  }

  /// How the next backup ends, for tests.
  BackupEvent backupEnd = const BackupSaved('Downloads/Light View/lightview-backup.lvbackup');

  @override
  Future<Outcome<PickedFile>> pickRestoreFile() async => picked;

  @override
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase}) async => restoreFile;

  @override
  Future<Restore> restore(PickedFile file, {String? passphrase}) async {
    if (restoreRefusal case final refusal?) return RestoreRefused(RefusedFile(refusal));
    restored = true;
    return const Restored((marks: 120, albums: 4, inLibrary: 118, waiting: 2, contents: 15700, skipped: 0));
  }

  BackupRefusal? restoreRefusal;

  @override
  Stream<({int read, int total})> restoreProgress() => const Stream.empty();

  SyncStatus choiceSync = SyncStatus.off;
  String? libraryPassphrase;
  final _syncChanges = StreamController<SyncStatus>.broadcast();

  void pushSyncStatus(SyncStatus status) => _syncChanges.add(choiceSync = status);

  bool driveAccess = false;

  /// Why the library's data on Drive can't be joined, for tests; null when it can.
  TurnOnRefusal? driveDataRefusal;

  /// When a sync here finishes: fixed, so screenshots are stable.
  static final syncedAt = DateTime(2026, 11, 11, 18, 40);

  /// Joins the library's data with this phone's passphrase or [passphrase], or starts it
  /// with this phone's, as the engine does, once a deletion under way is done; Google's consent always passes. The first
  /// sync "runs in the background": it is pushed done at once.
  /// While set, turning sync on waits for it, for tests.
  Completer<void>? holdTurnOn;

  @override
  Future<TurnOn> turnOn({String? passphrase}) async {
    await holdTurnOn?.future;
    if (driveDataRefusal case final refusal?) return TurnOnRefused(refusal);
    // As the engine's Keys stage: a deletion of Drive's data under way finishes first.
    await _deleting?.future;
    final library = libraryPassphrase;
    if (library == null) {
      // Started only with a passphrase it can read now, as the engine's Unlock stage.
      if (keptPassphrase == null || !knowsPassphrase || !_unlocked) {
        return const TurnOnNeedsPassphrase(libraryExists: false);
      }
      libraryPassphrase = keptPassphrase;
    } else if (passphrase != null) {
      if (_canonical(passphrase) != library) return const TurnOnWrongPassphrase();
      keptPassphrase = library;
      knowsPassphrase = _unlocked;
    } else if (keptPassphrase != library) {
      return const TurnOnNeedsPassphrase(libraryExists: true);
    }
    driveAccess = true;
    pushSyncStatus(SyncStatus(on: true, lastSynced: syncedAt));
    return TurnedOn(created: library == null);
  }

  /// As the engine's `Passphrase.parse`: no spaces or dashes, upper case, O as 0 and I and L
  /// as 1.
  static String _canonical(String passphrase) =>
      passphrase.replaceAll(RegExp('[ -]'), '').toUpperCase().replaceAll('O', '0').replaceAll(RegExp('[IL]'), '1');

  @override
  Stream<SyncStatus> syncStatus() async* {
    yield choiceSync;
    yield* _syncChanges.stream;
  }

  @override
  Future<void> turnOff() async => pushSyncStatus(SyncStatus.off);

  /// Each Sync now's `onMobileData`, for tests.
  final syncNowOnMobileData = <bool>[];

  @override
  Future<SyncStatus> syncNow({bool onMobileData = false}) async {
    syncNowOnMobileData.add(onMobileData);
    setStatus(
      LibraryStatus(
        state: _status.state,
        lastCheck: _status.lastCheck,
        usedTodayBytes: _status.usedTodayBytes,
        running: Stage.upload,
        stages: [
          (stage: Stage.upload, left: itemCount, waiting: null),
          (stage: Stage.copy, left: null, waiting: StageWait.charger),
        ],
      ),
    );
    pushSyncStatus(SyncStatus(on: choiceSync.on, lastSynced: syncedAt));
    return choiceSync;
  }

  /// Whether [cancelSync] was called, for tests.
  bool syncCancelled = false;

  @override
  Future<void> cancelSync() async {
    syncCancelled = true;
    setStatus(
      LibraryStatus(state: _status.state, lastCheck: _status.lastCheck, usedTodayBytes: _status.usedTodayBytes),
    );
  }

  @override
  Future<Devices> devices() async => choiceSync.on
      ? DevicesListed([
          (stream: 'pixel', name: 'Pixel 9a', lastSynced: syncedAt, thisDevice: true, stale: false),
          (
            stream: 'tab',
            name: 'Galaxy Tab S9',
            lastSynced: DateTime(2026, 11, 9, 21, 5),
            thisDevice: false,
            stale: false,
          ),
          (stream: 'old', name: 'Galaxy Tab A7', lastSynced: DateTime(2026, 5, 2), thisDevice: false, stale: true),
        ])
      : const DevicesNeedKey();

  /// The devices removed, for tests.
  final removedDevices = <String>[];

  static const removalPassphrase = 'R3M0VEDKEYQXAH4TB0WZ1R8C';

  @override
  Future<RemoveDevice> removeDevice(String stream) async {
    removedDevices.add(stream);
    _ask(SyncIntentKind.remove, stream);
    // Drawn and kept here at once, while the screen lock is fresh; published later.
    keptPassphrase = libraryPassphrase = removalPassphrase;
    knowsPassphrase = true;
    return const DeviceRemovedNewKey(removalPassphrase);
  }

  int _intentIds = 0;

  void _ask(SyncIntentKind kind, String? target) => _pushIntents([
    ...choiceSync.intents,
    (id: ++_intentIds, kind: kind, target: target, problem: null, failed: false, left: null),
  ]);

  void _pushIntents(List<SyncIntent> intents) => pushSyncStatus(
    SyncStatus(
      on: choiceSync.on,
      lastSynced: choiceSync.lastSynced,
      problem: choiceSync.problem,
      problemDevice: choiceSync.problemDevice,
      unlocking: choiceSync.unlocking,
      needsKey: choiceSync.needsKey,
      intents: intents,
    ),
  );

  @override
  Future<void> cancelIntent(int id) async {
    if (id == _deletingId) _deleted();
    _pushIntents([
      for (final i in choiceSync.intents)
        if (i.id != id) i,
    ]);
  }

  /// Whether deleting Light View's data in Drive was asked, for tests.
  bool driveDataDeleted = false;

  /// How long a deletion of Drive's data takes in the background; tests may change it.
  Duration deleteTakes = const Duration(seconds: 2);

  int? _deletingId;
  Timer? _deleteTimer;
  Completer<void>? _deleting;

  void _deleted() {
    _deleteTimer?.cancel();
    _deleting?.complete();
    _deleteTimer = _deleting = _deletingId = null;
  }

  @override
  Future<bool?> driveDataExists() async => driveAccess ? libraryPassphrase != null || choiceSync.on : null;

  /// Whether Drive answers [findDriveData], for tests.
  bool driveReachable = true;

  /// As the engine answers: the leave for Light View's Drive folder comes without asking
  /// once a device started the library's data there; null while Drive can't be reached.
  /// What Light View's data in Drive takes, as [driveSpace] gives it while Drive is
  /// reachable ([driveReachable]); tests may change it.
  DriveSpace driveSpaceGives = (
    total: 412 << 20,
    choices: 2 << 20,
    details: 310 << 20,
    previews: 0,
    copies: 100 << 20,
    free: 9 << 30,
  );

  @override
  Future<DriveSpace?> driveSpace() async => driveReachable ? driveSpaceGives : null;

  @override
  Future<bool?> findDriveData() async {
    if (!driveReachable) return null;
    if (libraryPassphrase != null) driveAccess = true;
    return libraryPassphrase != null;
  }

  /// Asks to delete the library's data on Drive and turns sync off here, as the engine does;
  /// Google's consent always passes. The deletion is pending for [deleteTakes], then done;
  /// asked again meanwhile, the one under way stands.
  @override
  Future<DeleteDriveData> deleteDriveData() async {
    if (_deletingId != null) return const DeleteDriveDataStarted();
    libraryPassphrase = null;
    driveDataDeleted = true;
    pushSyncStatus(SyncStatus.off);
    _ask(SyncIntentKind.deleteAll, null);
    final id = _deletingId = _intentIds;
    _deleting = Completer();
    _deleteTimer = Timer(deleteTakes, () => cancelIntent(id));
    return const DeleteDriveDataStarted();
  }

  @override
  Future<List<RepairOffer>> repairs(RepairTarget target) async => switch (target) {
    ItemsTarget(:final ids) => [
      RepairOffer(id: 'rederive', kind: RepairKind.rederive, label: 'Rederive', files: ids.length, recommended: true),
      RepairOffer(
        id: 'preview',
        kind: RepairKind.previewAgain,
        label: 'Preview again',
        files: ids.length,
        recommended: false,
        downloadBytes: _items.where((f) => ids.contains(f.item.id)).fold(0, (sum, f) => sum + f.bytes ~/ 5),
      ),
    ],
    LibraryTarget() => [
      if (_settings.previewScope != PreviewScope.all)
        const RepairOffer(
          id: 'extra',
          kind: RepairKind.extraPreviews,
          label: 'Extra previews',
          files: 5200,
          recommended: false,
          freedBytes: 1500000000,
          comesBackBytes: 7000000000,
        ),
    ],
  };

  @override
  Future<int> repair(RepairTarget target, Set<String> ids) async {
    repaired = ids;
    return (await repairs(target)).where((o) => ids.contains(o.id)).fold<int>(0, (n, o) => n + o.files);
  }

  @override
  Future<List<LibraryDay>> newestDays(int items) async {
    final newest = <LibraryDay>[];
    var count = 0;
    for (final day in _daysOf(timelineScope)) {
      if (count >= items) break;
      newest.add(day);
      count += day.count;
    }
    return newest;
  }

  @override
  Future<List<LibraryDay>> days(Scope scope) async => _daysOf(scope);

  List<LibraryDay> _daysOf(Scope scope) => _days.putIfAbsent(scope, () {
    final days = <LibraryDay>[];
    for (final f in _items.where(_filter(scope))) {
      final day = _dayOf(f.item);
      // Signed by its items and their marks, as the engine's days are.
      final mark = Object.hash(f.item.id, f.item.isFavorite, f.item.isMarkable);
      if (days.isNotEmpty && days.last.day == day) {
        final last = days.last;
        days[days.length - 1] = (day: day, count: last.count + 1, signature: Object.hash(last.signature, mark));
      } else {
        days.add((day: day, count: 1, signature: mark));
      }
    }
    return List.unmodifiable(days);
  });

  @override
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until) async {
    final inScope = _filter(scope);
    return [
      for (final f in _items)
        if (!_dayOf(f.item).isBefore(from) && _dayOf(f.item).isBefore(until) && inScope(f)) f.item,
    ];
  }

  @override
  Future<List<Facet>> places() async => _facets((f) => f.place).take(200).toList();

  @override
  Future<List<Facet>> cameras() async => _facets((f) => f.camera);

  @override
  Future<List<int>> years() async => {for (final f in _items.where((f) => !f.hidden)) f.item.capturedAt.year}.toList();

  List<Facet> _facets(String Function(_Fake) of) {
    final counts = <String, int>{};
    for (final f in _items.where((f) => !f.hidden)) {
      counts[of(f)] = (counts[of(f)] ?? 0) + 1;
    }
    return [for (final e in counts.entries) (name: e.key, count: e.value)]..sort((a, b) => b.count.compareTo(a.count));
  }

  void unread(String id) {
    final f = _items.firstWhere((f) => f.item.id == id);
    f.item = f.item.copyWith(isMarkable: false);
    _libraryChanged();
  }

  final Map<String, Opened> opened = {};

  final List<String> fetched = [];
  final List<String> readied = [];

  @override
  Future<ViewerItem> open(String itemId, {bool fetch = true}) async {
    (fetch ? fetched : readied).add(itemId);
    final details = _details(itemId);
    final faces = smartFeatures.peopleOn
        ? [
            for (final f in await people.facesIn(itemId))
              if (!f.personHidden) f,
          ]
        : null;
    final opened = this.opened[itemId] ?? (fetch ? await Completer<Opened>().future : const NotKept());
    return (opened: opened, details: details, faces: faces);
  }

  final _taps = StreamController<Destination>.broadcast();

  /// Taps a notification that opens [to], for tests.
  void tapNotification(Destination to) => _taps.add(to);

  @override
  Stream<Destination> navigation() => _taps.stream;

  /// The items whose originals [viewOriginal] was asked for, for tests.
  final List<String> originalsAsked = [];

  @override
  Future<Opened> viewOriginal(String itemId) {
    originalsAsked.add(itemId);
    return Completer<Opened>().future;
  }

  /// While set, saves and shares wait for it, as a download does, for tests.
  Completer<void>? holdExports;

  @override
  Future<ExportOutcome> save(Set<String> ids) async {
    await holdExports?.future;
    return _exported(ids);
  }

  @override
  Future<ExportOutcome> share(Set<String> ids, {required bool originals}) async {
    await holdExports?.future;
    return _exported(ids);
  }

  ExportOutcome _exported(Set<String> ids) {
    final hidden = _items.where((f) => f.hidden && ids.contains(f.item.id)).length;
    return ExportOutcome(done: ids.length - hidden, notDone: List.filled(hidden, NotExported.hidden));
  }

  /// What [exportProgress] pushes, for tests.
  ExportProgress? exporting;

  /// Whether [cancelExport] was called, for tests.
  bool exportCancelled = false;

  @override
  Future<void> cancelExport() async {
    exportCancelled = true;
    holdExports?.complete();
  }

  @override
  Stream<ExportProgress> exportProgress() => Stream.fromIterable([?exporting]);

  final Map<String, UnreadableCause> unreadable = {};

  ItemDetails? _details(String itemId) {
    final f = _items.where((f) => f.item.id == itemId).firstOrNull;
    if (f == null) return null;
    final item = f.item;
    return ItemDetails(
      name: f.name,
      folderPath: f.folder,
      sizeBytes: f.bytes,
      isVideo: item.kind == MediaKind.video,
      takenAt: item.capturedAt,
      utcOffset: const Duration(hours: 5, minutes: 30),
      dateFromFile: false,
      width: item.width,
      height: item.height,
      rotated: false,
      duration: item.duration,
      camera: f.camera,
      place: (city: f.place, region: null, country: 'India'),
      isMotionPhoto: item.isMotionPhoto,
      isLivePhoto: item.isLivePhoto,
      isFavorite: item.isFavorite,
      isArchived: f.archived,
      isHidden: f.hidden,
      isMarkable: item.isMarkable,
      unreadable:
          unreadable[itemId] ?? (_problems[ProblemGroup.unreadable]!.contains(f) ? UnreadableCause.damaged : null),
    );
  }

  @override
  Future<List<AlbumSummary>> albums() async => [
    for (final album in _albums)
      () {
        final items = _items.where(_filter(albumScope(album.id))).toList();
        return AlbumSummary(
          id: album.id,
          name: album.name,
          count: items.length,
          coverId: album.cover ?? items.firstOrNull?.item.id,
        );
      }(),
  ];

  @override
  Future<({Set<String> changed, Set<String> notReady})> setMark(Set<String> ids, Mark mark, {required bool on}) async {
    final changed = <String>{};
    final notReady = {
      for (final f in _items)
        if (ids.contains(f.item.id) && !f.item.isMarkable) f.item.id,
    };
    for (final f in _items.where((f) => ids.contains(f.item.id) && f.item.isMarkable)) {
      final was = switch (mark) {
        Mark.favorite => f.item.isFavorite,
        Mark.archived => f.archived,
        Mark.hidden => f.hidden,
      };
      if (was != on) changed.add(f.item.id);
      switch (mark) {
        case Mark.favorite:
          f.item = f.item.copyWith(isFavorite: on);
        case Mark.archived:
          f.archived = on;
        case Mark.hidden:
          f.hidden = on;
      }
    }
    _libraryChanged();
    return (changed: changed, notReady: notReady);
  }

  @override
  Future<({AlbumChange change, Set<String> notReady})> addToAlbum(String albumId, Set<String> ids) async {
    final album = _albums.where((a) => a.id == albumId).firstOrNull;
    if (album == null) return (change: AlbumChange.gone, notReady: const <String>{});
    for (final f in _items.where((f) => ids.contains(f.item.id))) {
      f.albums.add(album.name);
    }
    _libraryChanged();
    return (change: AlbumChange.done, notReady: const <String>{});
  }

  @override
  Future<AlbumChange> removeFromAlbum(String albumId, Set<String> ids) async {
    final album = _albums.where((a) => a.id == albumId).firstOrNull;
    if (album == null) return AlbumChange.gone;
    for (final f in _items.where((f) => ids.contains(f.item.id))) {
      f.albums.remove(album.name);
    }
    _libraryChanged();
    return AlbumChange.done;
  }

  /// A choice changed the library or its people: the generations move, so pages read them again.
  void _libraryChanged() {
    _days.clear();
    setStatus(
      LibraryStatus(
        state: _status.state,
        detailsLeft: _status.detailsLeft,
        previewsLeft: _status.previewsLeft,
        thumbnailsLeft: _status.thumbnailsLeft,
        tilesWaiting: _status.tilesWaiting,
        lastCheck: _status.lastCheck,
        nextCheck: _status.nextCheck,
        usedTodayBytes: _status.usedTodayBytes,
        waitingFor: _status.waitingFor,
        needsOwner: _status.needsOwner,
        libraryGeneration: _status.libraryGeneration + 1,
        peopleGeneration: _status.peopleGeneration + 1,
        running: _status.running,
        stages: _status.stages,
        network: _status.network,
      ),
    );
  }

  @override
  Future<String?> createAlbum(String name) async {
    final id = 'new-${_created++}';
    _albums.insert(0, (id: id, name: name, cover: null));
    return id;
  }

  @override
  Future<AlbumChange> renameAlbum(String id, String name) async =>
      _update(id, (a) => (id: a.id, name: name, cover: a.cover));

  @override
  Future<AlbumChange> deleteAlbum(String id) async {
    final before = _albums.length;
    _albums.removeWhere((a) => a.id == id);
    return _albums.length < before ? AlbumChange.done : AlbumChange.gone;
  }

  @override
  Future<AlbumChange> setAlbumCover(String id, String? itemId) async =>
      _update(id, (a) => (id: a.id, name: a.name, cover: itemId));

  AlbumChange _update(
    String id,
    ({String id, String name, String? cover}) Function(({String id, String name, String? cover})) change,
  ) {
    final i = _albums.indexWhere((a) => a.id == id);
    if (i < 0) return AlbumChange.gone;
    _albums.insert(0, change(_albums.removeAt(i)));
    return AlbumChange.done;
  }

  @override
  Future<AuthOutcome> authenticate(String reason) async {
    if (auth == AuthOutcome.passed) _unlockedAt = clock.now();
    return auth;
  }

  @override
  Future<void> setSecureScreen({required bool on}) async => _secureScreens = max(0, _secureScreens + (on ? 1 : -1));

  /// The last secret copied, for tests.
  String? copied;

  @override
  Future<void> copySecret(String text) async => copied = text;

  @override
  Future<SelectionSummary?> summary(Set<String> ids) async {
    if (ids.isEmpty) return null;
    final items = [
      for (final f in _items)
        if (ids.contains(f.item.id)) f,
    ];
    final videos = items.where((f) => f.item.kind == MediaKind.video).length;
    final days = items.map((f) => _dayOf(f.item)).toList()..sort();
    return SelectionSummary(
      count: items.length,
      photos: items.length - videos,
      videos: videos,
      bytes: items.fold(0, (sum, f) => sum + f.bytes),
      favorites: items.where((f) => f.item.isFavorite).length,
      first: days.first,
      last: days.last,
    );
  }

  static DateTime _dayOf(MediaItem item) =>
      DateTime.utc(item.capturedAt.year, item.capturedAt.month, item.capturedAt.day);

  static const _monthNames = [
    '01 January',
    '02 February',
    '03 March',
    '04 April',
    '05 May',
    '06 June',
    '07 July',
    '08 August',
    '09 September',
    '10 October',
    '11 November',
    '12 December',
  ];

  static const _places = ['Bengaluru', 'Mumbai', 'Panaji', 'Pune', 'Mysuru', 'Delhi', 'Kochi', 'Jaipur', 'Shimla'];
  static const _cameras = ['Pixel 9a', 'Galaxy Tab A9', 'iPhone 13', 'Canon EOS R6'];

  static _Fake _item(DateTime day, int index, int count) {
    final key = day.year * 10000 + day.month * 100 + day.day;
    final seed = key * 131 + index;
    final video = seed % 9 == 0;
    final portrait = (seed ~/ 9) % 3 == 0;
    final item = MediaItem(
      id: '$key-$index',
      kind: video ? MediaKind.video : MediaKind.photo,
      capturedAt: day.add(Duration(minutes: 22 * 60 - index * (20 * 60 ~/ count))),
      width: portrait ? 3000 : 4000,
      height: portrait ? 4000 : 3000,
      duration: video ? Duration(seconds: 5 + seed % 120) : null,
      isFavorite: seed % 37 == 0,
      isMotionPhoto: !video && seed % 43 == 0,
      isLivePhoto: !video && seed % 47 == 0,
    );
    return _Fake(
      item,
      archived: seed % 41 == 0,
      hidden: seed % 53 == 0,
      albums: {
        if (day.month == 12 && count > 15) 'Goa',
        if (seed % 23 == 0) 'Family',
        if (seed % 31 == 0) 'Pets',
        if (day.year == 2024 && seed % 13 == 0) 'Best of 2024',
      },
      // A month's first day sits in its year folder, so a year holds photos beside its months.
      folder: day.day == 1 ? '${day.year}' : '${day.year}/${_monthNames[day.month - 1]}',
      bytes: video ? 20000000 + seed % 180000000 : 2500000 + seed % 4000000,
      name: video ? 'VID_$seed.mp4' : (seed % 19 == 0 ? 'IMG_$seed.DNG' : 'IMG_$seed.HEIC'),
      place: _places[(key ~/ 7) % _places.length],
      camera: _cameras[(seed ~/ 5) % _cameras.length],
      types: {
        if (video) SearchType.videos else SearchType.photos,
        if (!video && seed % 19 == 0) SearchType.raw,
        if (!video && seed % 17 == 0) SearchType.screenshots,
        if (!video && seed % 29 == 0) SearchType.panoramas,
        if (!video && seed % 43 == 0) SearchType.motionPhotos,
        if (!video && seed % 47 == 0) SearchType.livePhotos,
      },
    );
  }
}

class _Fake {
  _Fake(
    this.item, {
    required this.archived,
    required this.hidden,
    required this.albums,
    required this.folder,
    required this.bytes,
    required this.name,
    required this.place,
    required this.camera,
    required this.types,
  });

  MediaItem item;
  bool archived;
  bool hidden;
  final Set<String> albums;
  final String folder;
  final int bytes;
  final String name;
  final String place;
  final String camera;
  final Set<SearchType> types;
}
