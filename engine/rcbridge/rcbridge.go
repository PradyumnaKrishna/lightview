// SPDX-License-Identifier: GPL-3.0-or-later

// Package rcbridge is Light View's read-only door into rclone, bound for Android with
// gomobile (see tools/rcbridge/build.sh). Modelled on RSAF's rcbridge (GPL-3.0-only,
// github.com/chenxiaolong/RSAF), reduced to what a read-only library needs; its
// envhack package is copied unchanged. GPLv3 §13 allows combining it with this
// AGPL-3.0 code, and envhack keeps its own licence.
//
// It exposes exactly four things: load a config held in memory, list a folder, open a
// file, and read a file at an offset. There is no call that writes, deletes, renames
// or makes folders, so nothing above this package can change the cloud.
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

	"github.com/rclone/rclone/fs"
	"github.com/rclone/rclone/fs/config"
	"github.com/unknwon/goconfig"

	// Must initialise first: copies the process environment into Go's, which a
	// gomobile library otherwise starts without (RSAF).
	_ "in.onpy.lightview/rcbridge/envhack"

	// Only the backends a Drive + crypt library needs; WebDAV serves the mock cloud.
	_ "github.com/rclone/rclone/backend/crypt"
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

// File is an open file. Reads at the position the last read ended continue the same
// download; a read elsewhere starts a new one there, so sequential reading (video,
// header scans) streams, and seeking costs one request.
type File struct {
	mu     sync.Mutex
	object fs.Object
	stream io.ReadCloser
	pos    int64
}

// Open opens path (relative to root) for reading. A file listed since the config was
// loaded opens with no request; reading it then fails as notFound if it has gone.
func Open(root string, path string) (*File, error) {
	remotesMu.Lock()
	object, ok := listed[listedKey(root, path)]
	remotesMu.Unlock()
	if ok {
		return &File{object: object}, nil
	}
	f, err := remote(root)
	if err != nil {
		return nil, classified(err)
	}
	object, err = f.NewObject(context.Background(), path)
	if err != nil {
		return nil, classified(err)
	}
	return &File{object: object}, nil
}

// Size of the file in bytes, as listed.
func (f *File) Size() int64 { return f.object.Size() }

// ReadAt fills buf from offset and returns how many bytes it read: fewer only at the
// end of the file, where it returns 0.
func (f *File) ReadAt(buf []byte, offset int64) (int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if offset >= f.object.Size() {
		return 0, nil
	}
	if f.stream == nil || offset != f.pos {
		if f.stream != nil {
			_ = f.stream.Close()
			f.stream = nil
		}
		stream, err := f.object.Open(context.Background(), &fs.SeekOption{Offset: offset})
		if err != nil {
			return 0, classified(err)
		}
		f.stream = stream
		f.pos = offset
	}
	n, err := io.ReadFull(f.stream, buf)
	f.pos += int64(n)
	if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
		_ = f.stream.Close()
		f.stream = nil
		return n, nil
	}
	return n, classified(err)
}

// Close ends any download in progress.
func (f *File) Close() error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.stream == nil {
		return nil
	}
	err := f.stream.Close()
	f.stream = nil
	return err
}

// classified prefixes err with its kind, which the engine maps to a source error:
// "notFound:", "rateLimited:", "auth:", "offline:" or "other:".
func classified(err error) error {
	if err == nil {
		return nil
	}
	var netErr net.Error
	message := err.Error()
	kind := "other"
	switch {
	case errors.Is(err, fs.ErrorObjectNotFound), errors.Is(err, fs.ErrorDirNotFound):
		kind = "notFound"
	// Drive answers 403 to rate limits too; rclone retries them, and one that still
	// fails means slowing down, not signing in again.
	case strings.Contains(message, "rateLimitExceeded"), strings.Contains(message, "userRateLimitExceeded"),
		strings.Contains(message, "429"):
		kind = "rateLimited"
	// Expired or revoked Google sign-in, refused credentials.
	case strings.Contains(message, "invalid_grant"), strings.Contains(message, "401"), strings.Contains(message, "403"):
		kind = "auth"
	case errors.As(err, &netErr), errors.Is(err, context.DeadlineExceeded), strings.Contains(message, "no such host"):
		kind = "offline"
	}
	return fmt.Errorf("%s: %w", kind, err)
}
