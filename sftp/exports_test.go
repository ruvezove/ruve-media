//go:build windows

package main

import (
	"fmt"

	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func junction(link, target string) error {
	// Temp-only names supplied by this fixture; quote via PowerShell single-quote escaping.
	quote := func(p string) string { return "'" + strings.ReplaceAll(p, "'", "''") + "'" }
	cmd := "New-Item -ErrorAction Stop -ItemType Junction -Path " + quote(link) + " -Target " + quote(target) + " | Out-Null"
	out, e := exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", cmd).CombinedOutput()
	if e != nil {
		return fmt.Errorf("%w: %s", e, out)
	}
	return nil
}
func read(r *ExportRoot, path string) (string, error) {
	f, e := r.openRead(path)
	if e != nil {
		return "", e
	}
	defer f.(io.Closer).Close()
	p, e := io.ReadAll(io.NewSectionReader(f, 0, 64))
	return string(p), e
}
func TestSelectedExportRoot(t *testing.T) {
	selected, out := t.TempDir(), t.TempDir()
	good := filepath.Join(selected, "normal.txt")
	bad := filepath.Join(out, "probe.txt")
	if e := os.WriteFile(good, []byte("permitted"), 0600); e != nil {
		t.Fatal(e)
	}
	if e := os.WriteFile(bad, []byte("outside marker"), 0600); e != nil {
		t.Fatal(e)
	}
	r, e := newExportRoot(selected)
	if e != nil {
		t.Fatal(e)
	}
	defer r.Close()
	if got, e := read(r, "/normal.txt"); got != "permitted" || e != nil {
		t.Fatalf("%v %q", e, got)
	}
	for _, p := range []string{"/../probe.txt", "/./normal.txt", "/normal.txt:private", "//outside/probe.txt", "/C:/probe.txt", "/COM1.txt", "/LPT².log", "/CONIN$", "/normal.txt.", "/normal.txt ", "/directory\\evil", `/\?C:probe.txt`} {
		if _, e := read(r, p); e == nil {
			t.Errorf("unexpected path allowed %q", p)
		}
	}
	t.Run("hardlinks", func(t *testing.T) {
		if e := os.Link(bad, filepath.Join(selected, "hard.txt")); e != nil {
			t.Fatal(e)
		}
		if _, e := read(r, "/hard.txt"); e == nil {
			t.Fatal("hard link readable")
		}
	})
	t.Run("junctions", func(t *testing.T) {
		for i, target := range []string{out, selected} {
			link := filepath.Join(selected, fmt.Sprintf("join%d", i))
			if e := junction(link, target); e != nil {
				t.Fatal(e)
			}
			if _, e := read(r, fmt.Sprintf("/join%d/%s", i, []string{"probe.txt", "normal.txt"}[i])); e == nil {
				t.Fatal("junction traversed")
			}
			if opened, e := newExportRoot(link); e == nil {
				opened.Close()
				t.Fatal("junction root opened")
			}
		}
	})
	t.Run("symlink", func(t *testing.T) {
		if e := os.Symlink(bad, filepath.Join(selected, "soft.txt")); e != nil {
			t.Skipf("unprivileged symlink unavailable: %v", e)
		}
		if _, e := read(r, "/soft.txt"); e == nil {
			t.Fatal("symlink traversed")
		}
	})
	t.Run("junction swaps", func(t *testing.T) {
		switchDir := filepath.Join(selected, "switch")
		if e := os.Mkdir(switchDir, 0700); e != nil {
			t.Fatal(e)
		}
		if e := os.WriteFile(filepath.Join(switchDir, "probe.txt"), []byte("permitted"), 0600); e != nil {
			t.Fatal(e)
		}
		f, e := r.openRead("/switch/probe.txt")
		if e != nil {
			t.Fatal(e)
		}
		detached := filepath.Join(selected, "detached")
		if os.Rename(switchDir, detached) == nil {
			f.(io.Closer).Close()
			t.Fatal("ancestor rename succeeded during open read")
		}
		f.(io.Closer).Close()
		done := make(chan error, 1)
		go func() {
			for i := 0; i < 6; i++ {
				if e := retryFixture(func() error { return os.Rename(switchDir, detached) }); e != nil {
					done <- e
					return
				}
				if e := junction(switchDir, out); e != nil {
					done <- e
					return
				}
				if e := retryFixture(func() error { return os.Remove(switchDir) }); e != nil {
					done <- e
					return
				}
				if e := retryFixture(func() error { return os.Rename(detached, switchDir) }); e != nil {
					done <- e
					return
				}
			}
			done <- nil
		}()
		reads := 0
		for {
			select {
			case e := <-done:
				if e != nil {
					t.Fatal(e)
				}
				if reads == 0 {
					t.Fatal("no concurrent attempts")
				}
				return
			default:
				got, e := read(r, "/switch/probe.txt")
				reads++
				if e == nil && got != "permitted" {
					t.Fatalf("outside data escaped: %q", got)
				}
			}
		}
	})
}

func retryFixture(action func() error) error {
	var e error
	for i := 0; i < 200; i++ {
		e = action()
		if e == nil {
			return nil
		}
		time.Sleep(3 * time.Millisecond)
	}
	return e
}
