// SPDX-License-Identifier: GPL-3.0-or-later

package rcbridge

import (
	"os"
	"testing"
)

type recordingSaver struct{ saved []string }

func (r *recordingSaver) Save(text string) { r.saved = append(r.saved, text) }

// Reads the mock cloud through crypt, as the app will. Needs the mock cloud serving
// (tools/mockcloud/mockcloud.sh serve) and LIGHTVIEW_MOCK_RCLONE_CONF naming its
// rsaf-device.conf; skipped otherwise.
func TestReadsTheMockCloudThroughCrypt(t *testing.T) {
	path := os.Getenv("LIGHTVIEW_MOCK_RCLONE_CONF")
	if path == "" {
		t.Skip("LIGHTVIEW_MOCK_RCLONE_CONF not set")
	}
	text, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := LoadConfig(string(text), &recordingSaver{}); err != nil {
		t.Fatal(err)
	}

	top, err := List("gcrypt:Photos", "")
	if err != nil {
		t.Fatal(err)
	}
	if top.Size() == 0 {
		t.Fatal("empty listing")
	}

	// Find a file somewhere below and read its last block, then its first: a seek each way.
	var dir, name string
	for queue := []string{""}; len(queue) > 0 && name == ""; queue = queue[1:] {
		entries, err := List("gcrypt:Photos", queue[0])
		if err != nil {
			t.Fatal(err)
		}
		for i := 0; i < entries.Size(); i++ {
			e := entries.Get(i)
			child := e.Name
			if queue[0] != "" {
				child = queue[0] + "/" + e.Name
			}
			if e.IsDir {
				queue = append(queue, child)
			} else if e.Size > 200_000 {
				dir, name = queue[0], child
				break
			}
		}
	}
	if name == "" {
		t.Fatal("no file over 200 kB found")
	}
	file, err := Open("gcrypt:Photos", name)
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	buf := make([]byte, 65536)
	if n, err := file.ReadAt(buf, file.Size()-1000); err != nil || n != 1000 {
		t.Fatalf("tail read: %d, %v", n, err)
	}
	if n, err := file.ReadAt(buf, 0); err != nil || n != len(buf) {
		t.Fatalf("head read: %d, %v", n, err)
	}
	t.Logf("read %s (in %q, %d bytes)", name, dir, file.Size())

	if _, err := Open("gcrypt:Photos", "no/such/file.jpg"); err == nil || err.Error()[:9] != "notFound:" {
		t.Fatalf("missing file: %v", err)
	}
}

// Measures the bridge alone against the mock cloud: every file's first 64 KiB (as a
// metadata read), then every file whole (as a master download). The mock cloud is
// local, so this is crypt and bridge cost with no network latency; the difference on
// a phone is Drive's. Run: LIGHTVIEW_MOCK_RCLONE_CONF=… go test -bench Reads -run '^$'
func BenchmarkReads(b *testing.B) {
	path := os.Getenv("LIGHTVIEW_MOCK_RCLONE_CONF")
	if path == "" {
		b.Skip("LIGHTVIEW_MOCK_RCLONE_CONF not set")
	}
	text, err := os.ReadFile(path)
	if err != nil {
		b.Fatal(err)
	}
	if err := LoadConfig(string(text), &recordingSaver{}); err != nil {
		b.Fatal(err)
	}
	type file struct {
		path string
		size int64
	}
	var files []file
	for queue := []string{""}; len(queue) > 0; queue = queue[1:] {
		entries, err := List("gcrypt:Photos", queue[0])
		if err != nil {
			b.Fatal(err)
		}
		for i := 0; i < entries.Size(); i++ {
			e := entries.Get(i)
			child := e.Name
			if queue[0] != "" {
				child = queue[0] + "/" + e.Name
			}
			if e.IsDir {
				queue = append(queue, child)
			} else {
				files = append(files, file{child, e.Size})
			}
		}
	}
	read := func(b *testing.B, length func(int64) int64) {
		var bytes int64
		for range b.N {
			for _, f := range files {
				opened, err := Open("gcrypt:Photos", f.path)
				if err != nil {
					b.Fatal(err)
				}
				buf := make([]byte, length(f.size))
				n, err := opened.ReadAt(buf, 0)
				if err != nil {
					b.Fatal(err)
				}
				bytes += int64(n)
				_ = opened.Close()
			}
		}
		b.ReportMetric(float64(len(files)*b.N)/b.Elapsed().Seconds(), "files/s")
		b.SetBytes(bytes / int64(b.N))
	}
	b.Run("Headers", func(b *testing.B) { read(b, func(size int64) int64 { return min(size, 64*1024) }) })
	b.Run("Whole", func(b *testing.B) { read(b, func(size int64) int64 { return size }) })
}
