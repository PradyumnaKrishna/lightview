// SPDX-License-Identifier: GPL-3.0-or-later

// Package rcbridge is Light View's read-only door into rclone, bound for Android with
// gomobile (see tools/rcbridge/build.sh). Modelled on RSAF's rcbridge (GPL-3.0-only,
// github.com/chenxiaolong/RSAF), reduced to what a read-only library needs; its
// envhack package is copied unchanged. GPLv3 §13 allows combining it with this
// AGPL-3.0 code, and envhack keeps its own licence.
//
// It exposes exactly these: load a config held in memory, list a folder, ask whether
// a file is there, open a file, read a file at an offset, and count the bytes a file's
// reads received. There is no call that writes, deletes, renames or makes folders, so
// nothing above this package can change the cloud.
//
// The config never touches the disk here: it lives in memory, and whenever rclone
// saves it (a refreshed Google token) the new text goes to the ConfigSaver, which
// encrypts it with the Android Keystore.
package rcbridge

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"sync"
	"sync/atomic"

	"github.com/rclone/rclone/backend/crypt"
	"github.com/rclone/rclone/fs"
	"github.com/rclone/rclone/fs/config"
	"github.com/unknwon/goconfig"
	"golang.org/x/oauth2"
	"google.golang.org/api/googleapi"

	// Must initialise first: copies the process environment into Go's, which a
	// gomobile library otherwise starts without (RSAF).
	_ "in.onpy.lightview/rcbridge/envhack"

	// Only the backends a Drive + crypt library needs (crypt is imported above, to
	// meter its reads); WebDAV serves the mock cloud.
	_ "github.com/rclone/rclone/backend/drive"
	_ "github.com/rclone/rclone/backend/webdav"
)

func init() {
	// Go looks for CA certificates in fixed places, and Android 14 moved the system
	// store to the Conscrypt APEX (golang/go#71258); without this, every HTTPS request
	// (Google Drive) fails certificate checks. Android's system CA files are PEM, which
	// SSL_CERT_DIR can load. User-added CAs (DER) are not trusted, unlike in RSAF.
	if _, set := os.LookupEnv("SSL_CERT_DIR"); !set {
		_ = os.Setenv("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
	}
	// As RSAF's RbInit: never prompt (there is no terminal), identify as rclone (the
	// default user agent is just "rclone/"), and avoid Go's HTTP/2 client, which is
	// slow for large downloads (rclone/rclone#8379).
	ci := fs.GetConfig(context.Background())
	ci.AskPassword = false
	ci.UserAgent = fmt.Sprintf("rclone/%s", fs.VersionTag)
	ci.DisableHTTP2 = true
}

// ConfigSaver receives the config's full text whenever rclone changes it.
type ConfigSaver interface {
	Save(text string)
}

// memoryStorage implements rclone's config.Storage over an in-memory INI file.
type memoryStorage struct {
	mu    sync.Mutex
	file  *goconfig.ConfigFile
	saver ConfigSaver
}

func (s *memoryStorage) GetSectionList() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.file.GetSectionList()
}

func (s *memoryStorage) HasSection(section string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.file.GetSection(section)
	return err == nil
}

func (s *memoryStorage) DeleteSection(section string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.file.DeleteSection(section)
}

func (s *memoryStorage) GetKeyList(section string) []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.file.GetKeyList(section)
}

func (s *memoryStorage) GetValue(section string, key string) (string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	value, err := s.file.GetValue(section, key)
	return value, err == nil
}

func (s *memoryStorage) SetValue(section string, key string, value string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.file.SetValue(section, key, value)
}

func (s *memoryStorage) DeleteKey(section string, key string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.file.DeleteKey(section, key)
}

// Load is a no-op: the text was given to LoadConfig.
func (s *memoryStorage) Load() error { return nil }

func (s *memoryStorage) Save() error {
	text, err := s.Serialize()
	if err != nil {
		return err
	}
	if s.saver != nil {
		s.saver.Save(text)
	}
	return nil
}

func (s *memoryStorage) Serialize() (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out bytes.Buffer
	if err := goconfig.SaveConfigData(s.file, &out); err != nil {
		return "", err
	}
	return out.String(), nil
}

// LoadConfig makes text (an unencrypted rclone.conf) the config rclone uses, sending
// later changes to saver. Remotes opened before are forgotten.
func LoadConfig(text string, saver ConfigSaver) error {
	file, err := goconfig.LoadFromReader(strings.NewReader(text))
	if err != nil {
		return fmt.Errorf("other: %w", err)
	}
	config.SetData(&memoryStorage{file: file, saver: saver})
	remotesMu.Lock()
	remotes = map[string]fs.Fs{}
	listed = map[string]fs.Object{}
	remotesMu.Unlock()
	return nil
}

var (
	remotesMu sync.Mutex
	remotes   = map[string]fs.Fs{}
	// Files as last listed, by root and path. Opening one of these needs no lookup:
	// on Drive, NewObject costs an API call per file (a search by name in its folder),
	// which a listing already answered, and every call counts against Drive's rate limit.
	listed = map[string]fs.Object{}
)

func listedKey(root string, path string) string { return root + "\x00" + path }

// remote returns the rclone Fs for root ("gcrypt:Photos"), made once and reused.
func remote(root string) (fs.Fs, error) {
	remotesMu.Lock()
	defer remotesMu.Unlock()
	if f, ok := remotes[root]; ok {
		return f, nil
	}
	f, err := fs.NewFs(context.Background(), root)
	if err != nil {
		return nil, err
	}
	remotes[root] = f
	return f, nil
}

// Entry is one item of a folder listing.
type Entry struct {
	Name string
	// Size in bytes; -1 for folders.
	Size int64
	// Modified time, epoch milliseconds.
	ModifiedMillis int64
	IsDir          bool
}

// EntryList is a folder listing (gomobile cannot pass slices of structs).
type EntryList struct{ entries []*Entry }

func (l *EntryList) Size() int            { return len(l.entries) }
func (l *EntryList) Get(index int) *Entry { return l.entries[index] }

// List returns the folder dir (relative to root; "" for the root itself).
func List(root string, dir string) (*EntryList, error) {
	f, err := remote(root)
	if err != nil {
		return nil, classified(err)
	}
	ctx := context.Background()
	items, err := f.List(ctx, dir)
	if err != nil {
		return nil, classified(err)
	}
	list := &EntryList{}
	for _, item := range items {
		name := item.Remote()
		if i := strings.LastIndex(name, "/"); i >= 0 {
			name = name[i+1:]
		}
		entry := &Entry{Name: name, Size: item.Size(), ModifiedMillis: item.ModTime(ctx).UnixMilli()}
		if _, ok := item.(fs.Directory); ok {
			entry.IsDir = true
			entry.Size = -1
		} else if object, ok := item.(fs.Object); ok {
			remotesMu.Lock()
			listed[listedKey(root, item.Remote())] = object
			remotesMu.Unlock()
		}
		list.entries = append(list.entries, entry)
	}
	return list, nil
}

// File is an open file. Each read that cannot continue the request in progress starts
// a new one, and how far that request asks depends on the file's mode:
//
//   - without read-ahead (header and preview reads), exactly the bytes the read asked
//     for, so nothing beyond them crosses the network;
//   - with read-ahead (whole-file downloads, playback), everything from there to the
//     end of the file, so sequential reads stream through one request.
//
// Over crypt, a request after the first reuses the file header the first one read, so
// it costs one HTTP request rather than two; crypt still fetches whole 64 KiB blocks.
type File struct {
	mu sync.Mutex
	// Every request of this file runs under ctx, so Close can end one that hangs (a
	// stalled download) from another thread, while the read holds mu.
	ctx       context.Context
	cancel    context.CancelFunc
	object    fs.Object
	readAhead bool
	stream    io.ReadCloser
	// Where stream delivers next, and the end (exclusive) of what it was asked for;
	// -1 when it runs to the end of the file.
	pos, end int64
	received atomic.Int64
}

// Open opens path (relative to root) for reading, with read-ahead or without (see
// File). A file listed since the config was loaded opens with no request; reading it
// then fails as notFound if it has gone.
func Open(root string, path string, readAhead bool) (*File, error) {
	remotesMu.Lock()
	object, ok := listed[listedKey(root, path)]
	remotesMu.Unlock()
	if !ok {
		f, err := remote(root)
		if err != nil {
			return nil, classified(err)
		}
		object, err = f.NewObject(context.Background(), path)
		if err != nil {
			return nil, classified(err)
		}
	}
	ctx, cancel := context.WithCancel(context.Background())
	file := &File{readAhead: readAhead, ctx: ctx, cancel: cancel}
	file.object = metered(object, &file.received)
	return file, nil
}

// Stat asks the cloud whether path (relative to root) is still a file, with one
// metadata request and no download; nil means it is. Unlike Open it never answers
// from an earlier listing: the engine asks it about files its latest walk did not see.
func Stat(root string, path string) error {
	f, err := remote(root)
	if err != nil {
		return classified(err)
	}
	object, err := f.NewObject(context.Background(), path)
	key := listedKey(root, path)
	remotesMu.Lock()
	if err == nil {
		listed[key] = object
	} else if errors.Is(err, fs.ErrorObjectNotFound) || errors.Is(err, fs.ErrorIsDir) {
		delete(listed, key)
	}
	remotesMu.Unlock()
	if errors.Is(err, fs.ErrorIsDir) {
		// A folder now stands where the file was: the file is gone.
		return fmt.Errorf("notFound: %w", err)
	}
	return classified(err)
}

// Size of the file in bytes, as listed.
func (f *File) Size() int64 { return f.object.Size() }

// Received is how many bytes the backend has delivered for this file so far: for a
// crypt file the ciphertext, with its block headers and whole blocks, so it is what
// crossed the network rather than what was asked for. Safe to call during a read.
func (f *File) Received() int64 { return f.received.Load() }

// ReadAt fills buf from offset and returns how many bytes it read: fewer only at the
// end of the file, where it returns 0.
func (f *File) ReadAt(buf []byte, offset int64) (int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	size := f.object.Size()
	if offset >= size {
		return 0, nil
	}
	if remaining := size - offset; int64(len(buf)) > remaining {
		buf = buf[:remaining]
	}
	want := int64(len(buf))
	if f.stream == nil || offset != f.pos || (f.end >= 0 && offset+want > f.end) {
		if err := f.request(offset, want); err != nil {
			return 0, classified(err)
		}
	}
	n, err := io.ReadFull(f.stream, buf)
	f.pos += int64(n)
	if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
		// Shorter than listed: the engine reports the short read as a failed read.
		_ = f.stream.Close()
		f.stream = nil
		return n, nil
	}
	return n, classified(err)
}

// request points the stream at offset, asking for want bytes or, with read-ahead, the
// rest of the file. Call with f.mu held.
func (f *File) request(offset int64, want int64) error {
	end, limit := int64(-1), int64(-1)
	if !f.readAhead {
		end, limit = offset+want, want
	}
	ctx := f.ctx
	if f.stream != nil {
		// A crypt stream seeks without reading the file header again.
		if seeker, ok := f.stream.(fs.RangeSeeker); ok {
			if _, err := seeker.RangeSeek(ctx, offset, io.SeekStart, limit); err == nil {
				f.pos, f.end = offset, end
				return nil
			}
		}
		_ = f.stream.Close()
		f.stream = nil
	}
	var option fs.OpenOption = &fs.SeekOption{Offset: offset}
	if end >= 0 {
		option = &fs.RangeOption{Start: offset, End: end - 1}
	}
	stream, err := f.object.Open(ctx, option)
	if err != nil {
		return err
	}
	f.stream, f.pos, f.end = stream, offset, end
	return nil
}

// Close ends any download in progress, a read blocked in another thread included,
// which then fails; the file reads nothing after it.
func (f *File) Close() error {
	f.cancel()
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.stream == nil {
		return nil
	}
	err := f.stream.Close()
	f.stream = nil
	return err
}

// metered returns object with every byte its backend delivers added to received. A
// crypt object is copied with its underlying object wrapped, so the count is of
// ciphertext; the listed object itself is left as it was.
func metered(object fs.Object, received *atomic.Int64) fs.Object {
	if encrypted, ok := object.(*crypt.Object); ok {
		copied := *encrypted
		copied.Object = &countingObject{Object: encrypted.Object, received: received}
		return &copied
	}
	return &countingObject{Object: object, received: received}
}

// countingObject counts the bytes read from every stream it opens.
type countingObject struct {
	fs.Object
	received *atomic.Int64
}

func (o *countingObject) Open(ctx context.Context, options ...fs.OpenOption) (io.ReadCloser, error) {
	stream, err := o.Object.Open(ctx, options...)
	if err != nil {
		return nil, err
	}
	return &countingReader{ReadCloser: stream, received: o.received}, nil
}

type countingReader struct {
	io.ReadCloser
	received *atomic.Int64
}

func (r *countingReader) Read(p []byte) (int, error) {
	n, err := r.ReadCloser.Read(p)
	r.received.Add(int64(n))
	return n, err
}

// classified prefixes err with its kind, which the engine maps to a source error:
// "notFound:", "rateLimited:", "auth:", "offline:" or "other:" (a failure of this file
// alone). Drive's answers are read from their status and reason codes, never from the
// message, which carries URLs and file IDs.
func classified(err error) error {
	if err == nil {
		return nil
	}
	var apiErr *googleapi.Error
	var tokenErr *oauth2.RetrieveError
	var netErr net.Error
	kind := "other"
	switch {
	case errors.Is(err, fs.ErrorObjectNotFound), errors.Is(err, fs.ErrorDirNotFound):
		kind = "notFound"
	// An expired or revoked Google sign-in.
	case errors.As(err, &tokenErr), strings.Contains(err.Error(), "invalid_grant"):
		kind = "auth"
	case errors.As(err, &apiErr):
		kind = driveKind(apiErr)
	case errors.As(err, &netErr), errors.Is(err, context.DeadlineExceeded):
		kind = "offline"
	}
	return fmt.Errorf("%s: %w", kind, err)
}

// driveKind is what a Drive API error means for the library. Drive answers 403 both
// to rate limits and to refusals about one file (its download quota, a flagged file),
// so the reason decides; a rate limit rclone still failed after its retries means
// slowing down, not signing in again.
func driveKind(err *googleapi.Error) string {
	reasons := make([]string, 0, len(err.Errors))
	for _, item := range err.Errors {
		reasons = append(reasons, item.Reason)
	}
	has := func(names ...string) bool {
		for _, name := range names {
			for _, reason := range reasons {
				if reason == name {
					return true
				}
			}
		}
		return false
	}
	switch {
	case err.Code == 429, has("rateLimitExceeded", "userRateLimitExceeded"):
		return "rateLimited"
	case err.Code == 404:
		return "notFound"
	case err.Code == 401:
		return "auth"
	case err.Code == 403 && has("downloadQuotaExceeded", "cannotDownloadAbusiveFile", "fileNotDownloadable"):
		return "other"
	case err.Code == 403:
		return "auth"
	case err.Code >= 500:
		return "offline"
	}
	return "other"
}
