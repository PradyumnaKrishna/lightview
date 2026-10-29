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
