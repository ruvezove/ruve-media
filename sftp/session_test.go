package main

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
	"io"
	"net"
	"os"
	"path/filepath"
	"testing"
	"time"
)

type buffered struct {
	net.Conn
	out  chan []byte
	done chan struct{}
}

func wrap(c net.Conn) *buffered {
	b := &buffered{c, make(chan []byte, 64), make(chan struct{})}
	go func() {
		defer close(b.done)
		for {
			select {
			case x := <-b.out:
				if _, e := c.Write(x); e != nil {
					return
				}
			case <-time.After(3 * time.Second):
				return
			}
		}
	}()
	return b
}
func (b *buffered) Write(p []byte) (int, error) {
	select {
	case b.out <- bytes.Clone(p):
		return len(p), nil
	case <-b.done:
		return 0, io.ErrClosedPipe
	case <-time.After(2 * time.Second):
		return 0, io.ErrShortWrite
	}
}
func signer(t *testing.T) ssh.Signer {
	k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		t.Fatal(e)
	}
	s, e := ssh.NewSignerFromKey(k)
	if e != nil {
		t.Fatal(e)
	}
	return s
}

type files struct{}

func (files) Fileread(r *sftp.Request) (io.ReaderAt, error) {
	if r.Filepath != "/export/probe.txt" {
		return nil, os.ErrNotExist
	}
	return bytes.NewReader([]byte("synthetic probe")), nil
}
func (files) Filewrite(*sftp.Request) (io.WriterAt, error)  { return nil, os.ErrPermission }
func (files) Filecmd(*sftp.Request) error                   { return os.ErrPermission }
func (files) Filelist(*sftp.Request) (sftp.ListerAt, error) { return nil, os.ErrPermission }
func TestSftpNoListener(t *testing.T) {
	host, dev, wrong := signer(t), signer(t), signer(t)
	src, second, ext := t.TempDir(), t.TempDir(), t.TempDir()
	for _, f := range [][2]string{{filepath.Join(src, "probe.txt"), "first marker"}, {filepath.Join(second, "probe.txt"), "second marker"}, {filepath.Join(ext, "probe.txt"), "outside marker"}} {
		if e := os.WriteFile(f[0], []byte(f[1]), 0600); e != nil {
			t.Fatal(e)
		}
	}
	if e := os.Link(filepath.Join(ext, "probe.txt"), filepath.Join(src, "hard.txt")); e != nil {
		t.Fatal(e)
	}
	if e := junction(filepath.Join(src, "junction"), ext); e != nil {
		t.Fatal(e)
	}
	aRoot, e := newExportRoot(src)
	if e != nil {
		t.Fatal(e)
	}
	defer aRoot.Close()
	bRoot, e := newExportRoot(second)
	if e != nil {
		t.Fatal(e)
	}
	defer bRoot.Close()
	v := virtualExports{"selected": aRoot, "other": bRoot}
	for _, tc := range []struct {
		name    string
		key     ssh.Signer
		host    ssh.PublicKey
		success bool
	}{
		{"pinned and paired", dev, host.PublicKey(), true}, {"host mismatch", dev, wrong.PublicKey(), false}, {"device mismatch", wrong, host.PublicKey(), false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			a, b := net.Pipe()
			defer a.Close()
			defer b.Close()
			a.SetDeadline(time.Now().Add(4 * time.Second))
			b.SetDeadline(time.Now().Add(4 * time.Second))
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			stopped := make(chan struct{})
			go func() {
				defer close(stopped)
				session(ctx, wrap(a), serverConfig(ctx, host, dev.PublicKey()), v)
			}()
			cc, ch, req, e := ssh.NewClientConn(wrap(b), "fixture.invalid:22", &ssh.ClientConfig{User: user, Auth: []ssh.AuthMethod{ssh.PublicKeys(tc.key)}, HostKeyCallback: ssh.FixedHostKey(tc.host)})
			if !tc.success {
				if e == nil {
					cc.Close()
					t.Fatal("unexpected authentication")
				}
				return
			}
			if e != nil {
				t.Fatal(e)
			}
			client := ssh.NewClient(cc, ch, req)
			defer client.Close()
			fwd, e := client.Dial("tcp", "192.0.2.1:80")
			if e == nil {
				fwd.Close()
				t.Fatal("forward accepted")
			}
			wire, e := sftp.NewClient(client)
			if e != nil {
				t.Fatal(e)
			}
			defer wire.Close()
			f, e := wire.Open("/selected/probe.txt")
			if e != nil {
				t.Fatal(e)
			}
			got, e := io.ReadAll(f)
			f.Close()
			if string(got) != "first marker" || e != nil {
				t.Fatalf("read %s %v", got, e)
			}
			entries, e := wire.ReadDir("/")
			if e != nil || len(entries) != 2 {
				t.Fatalf("root list: %v %v", entries, e)
			}
			entries, e = wire.ReadDir("/selected")
			if e != nil || len(entries) != 1 || entries[0].Name() != "probe.txt" {
				t.Fatalf("selected list: %v %v", entries, e)
			}
			two, e := wire.Open("/other/probe.txt")
			if e != nil {
				t.Fatal(e)
			}
			got, e = io.ReadAll(two)
			two.Close()
			if e != nil || string(got) != "second marker" {
				t.Fatal("wrong selected root", e)
			}
			for _, p := range []string{"/selected/../selected/probe.txt", "/selected/probe.txt:ads", "/unknown/probe.txt", "/selected/hard.txt", "/selected/junction/probe.txt"} {
				if f, e := wire.Open(p); e == nil {
					f.Close()
					t.Fatalf("opened forbidden fixture %q", p)
				}
			}
			if e := wire.Rename("/selected/probe.txt", "/selected/new.txt"); e == nil {
				t.Fatal("rename accepted")
			}

			if f, e := wire.Create("/export/probe.txt"); e == nil {
				f.Close()
				t.Fatal("write accepted")
			}
			if f, e := wire.Open("/outside.txt"); e == nil {
				f.Close()
				t.Fatal("external path accepted")
			}
			if e := wire.Symlink("/outside.txt", "/export/link"); e == nil {
				t.Fatal("symlink accepted")
			}
			held := make([]*sftp.File, 0, 16)
			for i := 0; i < 16; i++ {
				h, e := wire.Open("/selected/probe.txt")
				if e != nil {
					t.Fatal(e)
				}
				held = append(held, h)
			}
			if h, e := wire.Open("/selected/probe.txt"); e == nil {
				h.Close()
				t.Fatal("handle limit")
			}
			for _, h := range held {
				if h.Close() != nil {
					t.Fatal("unable to close handle")
				}
			}
			extra, e := client.NewSession()
			if e == nil {
				extra.Close()
				t.Fatal("second SSH channel accepted")
			}
			pending, e := wire.Open("/selected/probe.txt")
			if e != nil {
				t.Fatal(e)
			}
			cancel()
			select {
			case <-stopped:
			case <-time.After(2 * time.Second):
				t.Fatal("session failed to stop")
			}
			if _, e := pending.Read(make([]byte, 1)); e == nil {
				t.Fatal("session handle still active")
			}
			pending.Close()

		})
	}
}

func TestExecAndShellRejected(t *testing.T) {
	for _, mode := range []string{"exec", "shell"} {
		t.Run(mode, func(t *testing.T) {
			host, dev := signer(t), signer(t)
			a, b := net.Pipe()
			defer a.Close()
			defer b.Close()
			ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
			defer cancel()
			go session(ctx, wrap(a), serverConfig(ctx, host, dev.PublicKey()), nil)
			sc, ch, req, err := ssh.NewClientConn(wrap(b), "fixture.invalid:22", &ssh.ClientConfig{User: user, Auth: []ssh.AuthMethod{ssh.PublicKeys(dev)}, HostKeyCallback: ssh.FixedHostKey(host.PublicKey())})
			if err != nil {
				t.Fatal(err)
			}
			client := ssh.NewClient(sc, ch, req)
			defer client.Close()
			c, e := client.NewSession()
			if e != nil {
				t.Fatal(e)
			}
			defer c.Close()
			if mode == "shell" {
				e = c.Shell()
			} else {
				e = c.Start("not-a-command")
			}
			if e == nil {
				t.Fatal("invalid channel request accepted")
			}
		})
	}
}
