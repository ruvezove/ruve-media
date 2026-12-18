package main

import (
	"github.com/pkg/sftp"
	"golang.org/x/sys/windows"
	"io"
	"io/fs"
	"os"
	"strings"
	"time"
)

type virtualExports map[string]*ExportRoot
type named struct {
	os.FileInfo
	label string
}

func (n named) Name() string { return n.label }

type vdir string

func (n vdir) Name() string     { return string(n) }
func (vdir) Size() int64        { return 0 }
func (vdir) Mode() fs.FileMode  { return fs.ModeDir | 0555 }
func (vdir) ModTime() time.Time { return time.Unix(0, 0) }
func (vdir) IsDir() bool        { return true }
func (vdir) Sys() any           { return nil }

type listing []os.FileInfo

func (l listing) ListAt(out []os.FileInfo, off int64) (int, error) {
	if off < 0 || off >= int64(len(l)) {
		return 0, io.EOF
	}
	n := copy(out, l[off:])
	if off+int64(n) >= int64(len(l)) {
		return n, io.EOF
	}
	return n, nil
}
func (v virtualExports) raw(p string) bool {
	if p == "." || p == "/" {
		return true
	}
	if len(p) < 2 || len(p) > 1024 || p[0] != '/' {
		return false
	}
	parts := strings.Split(p[1:], "/")
	if len(parts) > 16 || v[parts[0]] == nil {
		return false
	}
	for _, part := range parts {
		if !safeSegment(part) {
			return false
		}
	}
	return true
}
func (v virtualExports) root(p string) (*ExportRoot, string) {
	a, b, _ := strings.Cut(strings.TrimPrefix(p, "/"), "/")
	return v[a], b
}
func (v virtualExports) RealPath(p string) (string, error) {
	if !v.raw(p) {
		return "", fs.ErrPermission
	}
	if p == "." {
		return "/", nil
	}
	return p, nil
}
func (v virtualExports) Fileread(req *sftp.Request) (io.ReaderAt, error) {
	root, path := v.root(req.Filepath)
	if root == nil || path == "" {
		return nil, fs.ErrNotExist
	}
	return root.openRead("/" + path)
}
func (v virtualExports) Filewrite(*sftp.Request) (io.WriterAt, error) { return nil, fs.ErrPermission }
func (v virtualExports) Filecmd(*sftp.Request) error                  { return fs.ErrPermission }
func (v virtualExports) Filelist(req *sftp.Request) (sftp.ListerAt, error) {
	if req.Filepath == "/" {
		if req.Method != "List" {
			return listing{vdir("/")}, nil
		}
		out := listing{}
		for a := range v {
			out = append(out, vdir(a))
		}
		return out, nil
	}
	root, rel := v.root(req.Filepath)
	if root == nil {
		return nil, fs.ErrNotExist
	}
	return root.listOrStat(rel, req.Method == "List")
}
func (r *ExportRoot) listOrStat(rel string, list bool) (sftp.ListerAt, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.dirs) == 0 {
		return nil, fs.ErrClosed
	}
	h := r.dirs[len(r.dirs)-1]
	var stack []windows.Handle
	defer func() { closeHandles(stack) }()
	if rel != "" {
		parts := strings.Split(rel, "/")
		for i, part := range parts {
			if !safeSegment(part) {
				return nil, fs.ErrPermission
			}
			dir := i < len(parts)-1 || list
			next, e := nativeChild(h, part, dir)
			if e != nil && !list && i == len(parts)-1 {
				next, e = nativeChild(h, part, true)
				dir = true
			}
			if e != nil {
				return nil, fs.ErrPermission
			}
			stack = append(stack, next)
			if !validInfo(next, r.volume, dir) {
				return nil, fs.ErrPermission
			}
			h = next
			if i == len(parts)-1 && !list {
				file := os.NewFile(uintptr(h), "metadata")
				if file == nil {
					return nil, fs.ErrPermission
				}
				stack = stack[:len(stack)-1]
				defer file.Close()
				info, e := file.Stat()
				if e != nil {
					return nil, fs.ErrPermission
				}
				return listing{named{info, part}}, nil
			}
		}
	} else if !list {
		return listing{vdir("/")}, nil
	}
	parent, leaf := r.dirs[len(r.dirs)-2], r.leaf
	if rel != "" {
		parts := strings.Split(rel, "/")
		leaf = parts[len(parts)-1]
		parent = r.dirs[len(r.dirs)-1]
		if len(stack) > 1 {
			parent = stack[len(stack)-2]
		}
	}
	current, e := nativeChild(parent, leaf, true)
	if e != nil || !validInfo(current, r.volume, true) {
		if e == nil {
			windows.CloseHandle(current)
		}
		return nil, fs.ErrPermission
	}
	f := os.NewFile(uintptr(current), "directory")
	if f == nil {
		windows.CloseHandle(current)
		return nil, fs.ErrPermission
	}
	defer f.Close()
	entries, e := f.ReadDir(257)
	if e != nil && e != io.EOF {
		return nil, fs.ErrPermission
	}
	if len(entries) > 256 {
		return nil, fs.ErrPermission
	}
	var result listing
	for _, entry := range entries {
		if !safeSegment(entry.Name()) {
			continue
		}
		child, err := nativeChild(current, entry.Name(), entry.IsDir())
		if err != nil {
			continue
		}
		if !validInfo(child, r.volume, entry.IsDir()) {
			windows.CloseHandle(child)
			continue
		}
		file := os.NewFile(uintptr(child), "metadata")
		if file == nil {
			windows.CloseHandle(child)
			continue
		}
		info, err := file.Stat()
		file.Close()
		if err == nil {
			result = append(result, named{info, entry.Name()})
		}
	}
	return result, nil
}
