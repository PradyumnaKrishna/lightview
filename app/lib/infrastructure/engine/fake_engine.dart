// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';
import 'dart:typed_data';

import 'package:clock/clock.dart';

import '../../domain/models/activity.dart';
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
import '../../domain/models/photo_search.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../domain/models/storage_use.dart';
import '../../domain/models/sync.dart';
import '../../domain/models/trash_move.dart';
import '../../domain/models/viewer_item.dart';
import 'clients.dart';
import 'fake_people.dart';
import 'fake_smart_features.dart';

part 'fake_search.dart';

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
  final FakeSmartFeatures smartFeatures;

  late final FakePeople people = FakePeople(
    [for (final f in _items) f.item.id],
    named: namedPeople,
    onChanged: _libraryChanged,
  );
  final int namedPeople;

  late final FakeSearch search;

  FakeEngine({
    this.itemCount = 15600,
    DateTime? newest,
    int seed = 7,
    this.auth = AuthOutcome.passed,
    bool signedIn = true,
    FakeSmartFeatures? smartFeatures,
    this.namedPeople = 6,
    Duration photoSearchTime = Duration.zero,
  }) : smartFeatures = smartFeatures ?? FakeSmartFeatures(),
       _signedIn = [if (signedIn) userEmail] {
    if (!signedIn) _status = const LibraryStatus(state: SyncState.signedOut);
    search = FakeSearch(this, photoSearchTime: photoSearchTime);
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
        onPhone: false,
        photos: itemCount - videos,
        videos: videos,
        awaitingDetails: 0,
        scan: ScanComplete(DateTime.now().subtract(const Duration(hours: 3))),
        shared: false,
        account: userEmail,
        crypt: gcrypt,
      ));
    }
  }

  final int itemCount;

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

  bool get secureScreen => _secureScreens > 0;

  final List<_Fake> _items = [];
  final Map<LibraryScope, List<LibraryDay>> _days = {};

  /// A hidden folder's items are away from every page but its own.
  Iterable<_Fake> _in(LibraryScope scope) =>
      [..._items, if (scope case FolderScope(:final path)) ...?_inHiddenFolders[path]].where(_filter(scope));

  bool Function(_Fake) _filter(LibraryScope scope) => switch (scope) {
    TimelineScope() => (f) => f.shown,
    FavoritesScope() => (f) => f.shown && f.item.isFavorite,
    ArchivedScope() => (f) => !f.hidden && f.archived,
    HiddenScope() => (f) => f.hidden,
    // The fake's one tree is library folder 1's.
    FolderScope(:final sourceId, :final path) => (f) => f.shown && sourceId == 1 && f.folder == path,
    PersonScope(:final id) => (f) => f.shown && people.holds(id, f.item.id),
  };

  AppSettings _settings = const AppSettings(
    dailyLimit: DailyLimit.notSet,
    onMobile: {DataKind.opened, DataKind.check},
    previewsWhileChargingOnly: false,
    backupsWhileChargingOnly: false,
    previewScope: PreviewScope.all,
    pause: Running(),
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

  Set<String> repaired = const {};

  @override
  Future<Uint8List?> phoneThumbnail(String itemId, int side) async => null;

  /// The newest [count] items become the phone's own.
  void putOnPhone(int count) {
    for (final f in _items.take(count)) {
      f.item = f.item.copyWith(onPhone: true);
    }
    _libraryChanged();
  }

  /// [count] items taken the day after the newest, as a new photo or a change in Drive brings.
  void addNewer(int count) {
    final newest = _items.first.item.capturedAt;
    final day = DateTime.utc(newest.year, newest.month, newest.day + 1);
    _items.insertAll(0, [for (var i = 0; i < count; i++) _item(day, i, count)]);
    _libraryChanged();
  }

  /// Items in the fake phone's trash; the dialog says yes unless [trashRefused].
  List<MediaItem> get inTrash => [for (final f in _trashed) f.item];

  final _trashed = <_Fake>[];

  bool trashRefused = false;

  @override
  Future<int> moveToTrash(Set<String> ids, TrashMove move) async {
    if (trashRefused) return 0;
    if (move == TrashMove.toTrash) {
      final moving = [
        for (final f in _items)
          if (ids.contains(f.item.id) && f.item.onPhone) f,
      ];
      _items.removeWhere(moving.contains);
      final until = DateTime.now().add(const Duration(days: 30));
      for (final f in moving) {
        f.item = f.item.copyWith(trashedUntil: until);
      }
      _trashed.addAll(moving);
      if (moving.isNotEmpty) _libraryChanged();
      return moving.length;
    }
    final moving = [
      for (final f in _trashed)
        if (ids.contains(f.item.id)) f,
    ];
    _trashed.removeWhere(moving.contains);
    if (move == TrashMove.restore) {
      for (final f in moving) {
        f.item = f.item.copyWith();
      }
      _items
        ..addAll(moving)
        ..sort((a, b) => b.item.capturedAt.compareTo(a.item.capturedAt));
    }
    if (moving.isNotEmpty) _libraryChanged();
    return moving.length;
  }

  @override
  Future<List<MediaItem>> trashed() async => inTrash;

  final List<String> trashedPhotosRead = [];

  @override
  Future<Uint8List?> trashedPhoto(String itemId) async {
    trashedPhotosRead.add(itemId);
    return null;
  }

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
    running: s.running,
    active: s.active,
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
      originalCacheBytes: change is SetOriginalCache ? change.bytes : s.originalCacheBytes,
      groupByDate: change is SetGroupByDate ? change.on : s.groupByDate,
      timelineColumns: change is SetTimelineColumns ? change.columns : s.timelineColumns,
      folderColumns: change is SetFolderColumns ? change.columns : s.folderColumns,
      syncBackup: change is SetSyncBackup ? change.level : s.syncBackup,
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
    StoragePart.models: Feature.values.fold(0, (sum, f) => sum + smartFeatures.bytesOnPhone(f)),
    StoragePart.analysis: Feature.values.any((f) => smartFeatures.bytesOnPhone(f) > 0) ? _analysisBytes : 0,
    StoragePart.catalog: 60000000,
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

  @override
  Future<bool> openWebPage(String url) async => true;

  final List<String> sharedDiagnostics = [];

  @override
  Future<void> shareDiagnostics(String preface) async => sharedDiagnostics.add(preface);

  static const userEmail = 'user@example.com';

  static const CryptRemote gcrypt = (key: 'gcrypt', name: 'gcrypt', wraps: 'gdrive:Library');

  final List<String> _signedIn;
  final Map<String, String> accountLabels = {};
  final List<LibraryFolder> _folders = [];

  SignIn signInGives = const SignedIn(userEmail);
  CryptImport importGives = const CryptImported([gcrypt]);
  ReplaceCrypt replaceGives = const CryptReplaced();

  /// Files with accounts' pictures, by email.
  final Map<String, String> accountPhotos = {};

  /// Whether others share folders and drives with the accounts.
  bool driveShares = false;

  static PickableFolder _folder(String id, String name) => (id: id, name: name, place: null);

  static final Map<String, List<PickableFolder>> _drive = {
    'start': [
      (id: 'root', name: '', place: DrivePlace.myDrive),
      (id: 'drives', name: '', place: DrivePlace.sharedDrives),
      (id: 'shared', name: '', place: DrivePlace.sharedWithMe),
    ],
    'drives': [_folder('team', 'Family')],
    'team': [_folder('team/scans', 'Scans')],
    'shared': [_folder('goa', 'Goa trip')],
    'root': [_folder('lib', 'Library'), _folder('backups', 'Backups'), _folder('docs', 'Documents')],
    'backups': const [],
    'docs': const [],
    'lib': [for (var y = 2026; y >= 2017; y--) _folder('lib/$y', '$y')],
    for (var y = 2026; y >= 2017; y--) 'lib/$y': [for (final m in _monthNames) _folder('lib/$y/$m', m)],
  };

  String? googleClientId = 'fake.apps.googleusercontent.com';

  @override
  Future<List<DriveAccount>> accounts() async => [
    for (final email in {..._signedIn, ..._folders.map((f) => f.account).nonNulls})
      (email: email, label: accountLabels[email], signedIn: _signedIn.contains(email)),
  ];

  @override
  Future<String?> accountPhoto(String email) async => accountPhotos[email];

  @override
  Future<String?> googleClient() async => googleClientId;

  @override
  Future<ClientImport> importGoogleClient() async {
    googleClientId = 'imported.apps.googleusercontent.com';
    _signedIn.clear();
    return ClientImport.imported;
  }

  @override
  Future<bool> setGoogleClient(String id, String secret) async {
    if (!id.trim().endsWith('.apps.googleusercontent.com') || secret.trim().isEmpty) return false;
    googleClientId = id.trim();
    _signedIn.clear();
    return true;
  }

  @override
  Future<void> forgetGoogleClient() async {
    googleClientId = null;
    _signedIn.clear();
  }

  @override
  Future<SignIn> signIn({String? account}) async {
    if (googleClientId == null) return const SignInNoClient();
    if (signInGives case SignedIn(:final email)) {
      if (!_signedIn.contains(email)) _signedIn.add(email);
      setStatus(LibraryStatus(state: SyncState.upToDate, lastCheck: _status.lastCheck));
    }
    return signInGives;
  }

  @override
  Future<void> renameAccount(String email, String label) async =>
      label.trim().isEmpty ? accountLabels.remove(email) : accountLabels[email] = label.trim();

  @override
  Future<void> signOut(String email) async {
    _signedIn.remove(email);
    setStatus(LibraryStatus(state: SyncState.signedOut, lastCheck: _status.lastCheck));
  }

  @override
  Future<void> removeAccount(String email) async {
    _folders.removeWhere((f) => f.account == email);
    _signedIn.remove(email);
  }

  @override
  Future<CryptImport> importCrypt() async {
    return importGives;
  }

  @override
  Future<ReplaceCrypt> replaceCrypt(int folderId, CryptRemote remote) async => replaceGives;

  @override
  Future<Browse> browseTop(String account, CryptRemote? crypt) async => crypt == null
      ? _at(driveShares ? 'start' : 'root')
      : crypt.wraps == 'gdrive:'
      ? BrowseAt('root', crypt.name, _drive['root']!, place: DrivePlace.myDrive)
      : BrowseAt('lib', crypt.name, _drive['lib']!);

  @override
  Future<Browse> browse(String account, String id, CryptRemote? crypt) async => _at(id);

  @override
  Future<Browse> browseLink(String account, String link, CryptRemote? crypt) async {
    final id = Uri.tryParse(link)?.pathSegments.lastOrNull;
    return id != null && _drive.containsKey(id) ? _at(id) : const BrowseNotFound();
  }

  static Browse _at(String id) => BrowseAt(
    id,
    switch (id) {
      'root' => '',
      'lib' => 'Library',
      _ => id.split('/').last,
    },
    _drive[id] ?? const [],
    place: id == 'start' ? DrivePlace.start : null,
  );

  @override
  Future<AddFolderResult> addFolder(String account, PickableFolder folder, CryptRemote? crypt) async {
    final existing = _folders.where((f) => f.name == folder.name).firstOrNull;
    if (existing != null) return const FolderAlreadyAdded();
    final id = _folders.fold(0, (top, f) => max(top, f.id)) + 1;
    _folders.add((
      id: id,
      name: folder.name,
      encryption: crypt == null ? Encryption.plain : Encryption.crypt,
      onPhone: false,
      photos: 0,
      videos: 0,
      awaitingDetails: 0,
      scan: const ScanListing(),
      shared: false,
      account: account,
      crypt: crypt,
    ));
    return const FolderAdded();
  }

  @override
  Future<AddFolderResult> reconnectFolder(
    int sourceId,
    String account,
    PickableFolder folder,
    CryptRemote? crypt,
  ) async => const FolderAdded();

  @override
  Future<List<LibraryFolder>> libraryFolders() async => List.unmodifiable(_folders);

  PhoneAccess phoneAccessIs = PhoneAccess.ask;

  /// What Android's dialog leaves.
  PhoneAccess askGives = PhoneAccess.full;

  @override
  Future<PhoneAccess> phoneAccess() async => phoneAccessIs;

  @override
  Future<PhoneAccess> askForPhotos() async => phoneAccessIs = askGives;

  @override
  Future<AddFolderResult> addPhone() async {
    final existing = _folders.where((f) => f.onPhone).firstOrNull;
    if (existing != null) return const FolderAlreadyAdded();
    final id = _folders.fold(0, (top, f) => max(top, f.id)) + 1;
    _folders.add((
      id: id,
      name: 'phone',
      encryption: Encryption.plain,
      onPhone: true,
      photos: 0,
      videos: 0,
      awaitingDetails: 0,
      scan: ScanComplete(DateTime.now()),
      shared: false,
      account: null,
      crypt: null,
    ));
    return const FolderAdded();
  }

  void setFolderScan(int id, ScanState scan, {int awaitingDetails = 0}) {
    final i = _folders.indexWhere((f) => f.id == id);
    final f = _folders[i];
    _folders[i] = (
      id: f.id,
      name: f.name,
      encryption: f.encryption,
      onPhone: f.onPhone,
      photos: f.photos,
      videos: f.videos,
      awaitingDetails: awaitingDetails,
      scan: scan,
      shared: f.shared,
      account: f.account,
      crypt: f.crypt,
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
      onPhone: f.onPhone,
      photos: f.photos,
      videos: f.videos,
      awaitingDetails: f.awaitingDetails,
      scan: f.scan,
      shared: f.shared,
      account: f.account,
      crypt: f.crypt,
    );
    return RenameFolderResult.renamed;
  }

  final Map<int, Set<String>> hiddenSubfolders = {};

  final Map<int, Set<String>> hiddenEverywhere = {};

  final List<LibraryOnlyFolder> notShown = [];

  bool cryptFits = true;

  @override
  Future<List<LibraryOnlyFolder>> notShownFolders() async => List.unmodifiable(notShown);

  @override
  Future<ShowFolderResult> showFolder(String key) async {
    final folder = notShown.where((f) => f.key == key).firstOrNull;
    if (folder == null) return ShowFolderResult.notFound;
    if (!cryptFits) return ShowFolderResult.needsConfig;
    notShown.remove(folder);
    _folders.add((
      id: _folders.fold(0, (top, f) => max(top, f.id)) + 1,
      name: folder.name,
      encryption: Encryption.plain,
      onPhone: false,
      photos: 0,
      videos: 0,
      awaitingDetails: 0,
      // Read at once: a listing's bar would keep tests from settling.
      scan: ScanComplete(DateTime.now()),
      shared: false,
      account: userEmail,
      crypt: null,
    ));
    return ShowFolderResult.shown;
  }

  final Map<String, List<_Fake>> _inHiddenFolders = {};

  @override
  Future<List<Subfolder>> subfolders(int folderId, String path) async {
    if (folderId != 1) return const [];
    final prefix = path.isEmpty ? '' : '$path/';
    final names = {
      for (final f in [..._items, ..._inHiddenFolders.values.expand((away) => away)])
        if (f.folder.startsWith(prefix)) f.folder.substring(prefix.length).split('/').first,
    };
    final hidden = hiddenSubfolders[folderId] ?? const {};
    final everywhere = hiddenEverywhere[folderId] ?? const {};
    bool hides(String path) => hidden.contains(path) || everywhere.contains(path);
    return [
      for (final name in names.toList()..sort())
        (
          name: name,
          path: '$prefix$name',
          shown: !hides('$prefix$name'),
          everywhere: everywhere.contains('$prefix$name'),
          byId: true,
          cover: null,
        ),
    ];
  }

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
        onPhone: f.onPhone,
        photos: _items.length - videos,
        videos: videos,
        awaitingDetails: f.awaitingDetails,
        scan: f.scan,
        shared: f.shared,
        account: f.account,
        crypt: f.crypt,
      );
    }
    _libraryChanged();
    return ShowSubfolderResult.done;
  }

  @override
  Future<void> removeFolder(int id, {required bool fromLibrary}) async {
    final folder = _folders.where((f) => f.id == id).firstOrNull;
    if (folder == null) return;
    _folders.remove(folder);
    if (!fromLibrary) notShown.add((key: 'drive:$id', name: folder.name));
  }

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

  bool restored = false;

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
    if (holdBackup case final hold?) {
      await hold.future;
      yield const BackupCancelled();
      return;
    }
    yield backupEnd;
  }

  /// Set, a backup goes on until it is cancelled.
  Completer<void>? holdBackup;

  @override
  Future<void> cancelBackUp() async => holdBackup?.complete();

  BackupEvent backupEnd = const BackupSaved('Downloads/Light View/lightview-backup.lvbackup');

  @override
  Future<Outcome<PickedFile>> pickRestoreFile() async => picked;

  @override
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase}) async => restoreFile;

  @override
  Future<Restore> restore(PickedFile file, {String? passphrase}) async {
    if (restoreRefusal case final refusal?) return RestoreRefused(RefusedFile(refusal));
    restored = true;
    return const Restored((marks: 120, inLibrary: 118, waiting: 2, contents: 15700, skipped: 0));
  }

  BackupRefusal? restoreRefusal;

  @override
  Stream<({int read, int total})> restoreProgress() => const Stream.empty();

  SyncStatus choiceSync = SyncStatus.off;
  String? libraryPassphrase;
  final _syncChanges = StreamController<SyncStatus>.broadcast();

  void pushSyncStatus(SyncStatus status) => _syncChanges.add(choiceSync = status);

  bool driveAccess = false;

  TurnOnRefusal? driveDataRefusal;

  /// When a sync here finishes: fixed, so screenshots are stable.
  static final syncedAt = DateTime(2026, 11, 11, 18, 40);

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
        active: const {Stage.upload},
        stages: [
          (stage: Stage.upload, left: itemCount, waiting: null),
          (stage: Stage.copy, left: null, waiting: StageWait.charger),
        ],
      ),
    );
    pushSyncStatus(SyncStatus(on: choiceSync.on, lastSynced: syncedAt));
    return choiceSync;
  }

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

  bool driveDataDeleted = false;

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

  bool driveReachable = true;

  DriveSpace driveSpaceGives = (total: 105 << 20, choices: 102 << 20, previews: 0, free: 9 << 30);

  @override
  Future<DriveSpace?> driveSpace() async => driveReachable ? driveSpaceGives : null;

  @override
  Future<bool?> findDriveData() async {
    if (!driveReachable) return null;
    if (libraryPassphrase != null) driveAccess = true;
    return libraryPassphrase != null;
  }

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
  Future<List<RepairOffer>> repairs(Set<String> itemIds) async => [
    RepairOffer(id: 'rederive', kind: RepairKind.rederive, label: 'Rederive', files: itemIds.length, recommended: true),
    RepairOffer(
      id: 'preview',
      kind: RepairKind.previewAgain,
      label: 'Preview again',
      files: itemIds.length,
      recommended: false,
      downloadBytes: _items.where((f) => itemIds.contains(f.item.id)).fold(0, (sum, f) => sum + f.bytes ~/ 5),
    ),
  ];

  @override
  Future<int> repair(Set<String> itemIds, Set<String> ids) async {
    repaired = ids;
    return (await repairs(itemIds)).where((o) => ids.contains(o.id)).fold<int>(0, (n, o) => n + o.files);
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

  final List<LibraryScope> daysAsked = [];

  @override
  Future<List<LibraryDay>> days(LibraryScope scope) async {
    daysAsked.add(scope);
    return _daysOf(scope);
  }

  List<LibraryDay> _daysOf(LibraryScope scope) => _days.putIfAbsent(scope, () => _count(_in(scope)));

  List<LibraryDay> _count(Iterable<_Fake> items) {
    final days = <LibraryDay>[];
    for (final f in items) {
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
  }

  @override
  Future<List<MediaItem>> itemsBetween(LibraryScope scope, DateTime from, DateTime until) async {
    return [
      for (final f in _in(scope))
        if (!_dayOf(f.item).isBefore(from) && _dayOf(f.item).isBefore(until)) f.item,
    ];
  }

  void unread(String id) {
    final f = _items.firstWhere((f) => f.item.id == id);
    f.item = f.item.copyWith(isMarkable: false);
    _libraryChanged();
  }

  /// What a search that looks [within] may find, newest first.
  List<_Fake> _found(Set<SearchCollection> within) => [
    for (final f in _items)
      if (!f.hidden && (!f.archived || within.contains(SearchCollection.archive))) f,
    if (within.contains(SearchCollection.trash)) ..._trashed,
  ]..sort((a, b) => b.item.capturedAt.compareTo(a.item.capturedAt));

  /// How many items each [itemsOf] asked for.
  final List<int> itemsRead = [];

  @override
  Future<List<MediaItem>> itemsOf(List<String> ids, {Set<SearchCollection> within = const {}}) async {
    itemsRead.add(ids.length);
    final shown = {for (final f in _found(within)) f.item.id: f.item};
    return [for (final id in ids) ?shown[id]];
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
              if (!people.isHidden(f.personId)) f,
          ]
        : null;
    final opened = this.opened[itemId] ?? (fetch ? await Completer<Opened>().future : const NotKept());
    return (opened: opened, details: details, faces: faces);
  }

  final _taps = StreamController<Destination>.broadcast();

  void tapNotification(Destination to) => _taps.add(to);

  @override
  Stream<Destination> navigation() => _taps.stream;

  final List<String> originalsAsked = [];

  @override
  Future<Opened> viewOriginal(String itemId) {
    originalsAsked.add(itemId);
    return Completer<Opened>().future;
  }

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

  ExportProgress? exporting;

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
      folderId: 1,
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
      placeId: f.place,
      isMotionPhoto: item.isMotionPhoto,
      isLivePhoto: item.isLivePhoto,
      isFavorite: item.isFavorite,
      isArchived: f.archived,
      isHidden: f.hidden,
      isMarkable: item.isMarkable,
      onPhone: item.onPhone,
      unreadable:
          unreadable[itemId] ?? (_problems[ProblemGroup.unreadable]!.contains(f) ? UnreadableCause.damaged : null),
    );
  }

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
          f.item = f.item.copyWith(isArchived: on);
        case Mark.hidden:
          f.hidden = on;
      }
    }
    _libraryChanged();
    return (changed: changed, notReady: notReady);
  }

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
        running: _status.running,
        active: _status.active,
        stages: _status.stages,
        network: _status.network,
      ),
    );
  }

  @override
  Future<AuthOutcome> authenticate(String reason) async {
    if (auth == AuthOutcome.passed) _unlockedAt = clock.now();
    return auth;
  }

  @override
  Future<void> setSecureScreen({required bool on}) async => _secureScreens = max(0, _secureScreens + (on ? 1 : -1));

  String? copied;

  @override
  Future<void> copySecret(String text) async => copied = text;

  @override
  Future<SelectionSummary?> summary(Set<String> ids) async {
    final items = [
      for (final f in _items.followedBy(_trashed))
        if (ids.contains(f.item.id)) f,
    ];
    // As the engine: the items may have gone since they were selected.
    if (items.isEmpty) return null;
    return SelectionSummary(
      count: items.length,
      bytes: items.fold(0, (sum, f) => sum + f.bytes),
      favorites: items.where((f) => f.item.isFavorite).length,
      onPhone: items.where((f) => f.item.onPhone).length,
      archived: items.where((f) => f.archived).length,
      trashed: items.where((f) => f.item.trashedUntil != null).length,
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
  static const _cameras = ['Google Pixel 9a', 'Samsung SM-X115', 'Apple iPhone 13', 'Canon EOS R6', 'Google Pixel 7'];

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
      isArchived: seed % 41 == 0,
    );
    return _Fake(
      item,
      hidden: seed % 53 == 0,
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
    required this.hidden,
    required this.folder,
    required this.bytes,
    required this.name,
    required this.place,
    required this.camera,
    required this.types,
  });

  MediaItem item;
  bool hidden;

  bool get archived => item.isArchived;
  bool get shown => !hidden && !archived;
  final String folder;
  final int bytes;
  final String name;
  final String place;
  final String camera;
  final Set<SearchType> types;
}

/// The engine gives items as they are now; only the fake changes one in place.
extension on MediaItem {
  MediaItem copyWith({bool? isFavorite, bool? isMarkable, bool? onPhone, bool? isArchived, DateTime? trashedUntil}) =>
      MediaItem(
        id: id,
        kind: kind,
        capturedAt: capturedAt,
        width: width,
        height: height,
        duration: duration,
        isFavorite: isFavorite ?? this.isFavorite,
        isMotionPhoto: isMotionPhoto,
        isLivePhoto: isLivePhoto,
        isMarkable: isMarkable ?? this.isMarkable,
        thumbnailPath: thumbnailPath,
        onPhone: onPhone ?? this.onPhone,
        isArchived: isArchived ?? this.isArchived,
        trashedUntil: trashedUntil,
      );
}
