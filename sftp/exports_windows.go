//go:build windows

package main

import (
	"golang.org/x/sys/windows"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"unsafe"
)

type ExportRoot struct {
	mu     sync.RWMutex
	dirs   []windows.Handle
	volume uint32
	leaf   string
}

func safeSegment(s string) bool {
	if s == "" || len(s) > 255 || strings.HasSuffix(s, ".") || strings.HasSuffix(s, " ") {
		return false
	}
	for _, c := range s {
		if c < 32 || c == 127 || strings.ContainsRune("\\/:*?\"<>|", c) {
			return false
		}
	}
	base := strings.ToUpper(strings.TrimRight(strings.SplitN(s, ".", 2)[0], " "))
	switch base {
	case "CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$":
		return false
	}
	if strings.HasPrefix(base, "COM") || strings.HasPrefix(base, "LPT") {
		for _, r := range "0123456789¹²³" {
			if base[3:] == string(r) {
				return false
			}
		}
	}
	return true
}
func nativeChild(parent windows.Handle, name string, dir bool) (h windows.Handle, e error) {
	u, e := windows.NewNTUnicodeString(name)
	if e != nil {
		return 0, fs.ErrPermission
	}
	oa := windows.OBJECT_ATTRIBUTES{RootDirectory: parent, ObjectName: u, Attributes: windows.OBJ_CASE_INSENSITIVE | windows.OBJ_DONT_REPARSE}
	oa.Length = uint32(unsafe.Sizeof(oa))
	var ios windows.IO_STATUS_BLOCK
	flags := uint32(windows.FILE_OPEN_REPARSE_POINT | windows.FILE_SYNCHRONOUS_IO_NONALERT)
	if dir {
		flags |= windows.FILE_DIRECTORY_FILE
	} else {
		flags |= windows.FILE_NON_DIRECTORY_FILE
	}
	// No FILE_SHARE_DELETE: keep ancestors fixed until the last returned reading handle closes.
	e = windows.NtCreateFile(&h, windows.FILE_GENERIC_READ, &oa, &ios, nil, 0, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, windows.FILE_OPEN, flags, 0, 0)
	if e != nil {
		return 0, fs.ErrPermission
	}
	return h, nil
}
func attributes(h windows.Handle) (windows.ByHandleFileInformation, error) {
	var f windows.ByHandleFileInformation
	e := windows.GetFileInformationByHandle(h, &f)
	return f, e
}
func validInfo(h windows.Handle, volume uint32, dir bool) bool {
	t, e := windows.GetFileType(h)
	f, err := attributes(h)
	return e == nil && t == windows.FILE_TYPE_DISK && err == nil && f.VolumeSerialNumber == volume &&
		f.FileAttributes&(windows.FILE_ATTRIBUTE_REPARSE_POINT|windows.FILE_ATTRIBUTE_DEVICE|windows.FILE_ATTRIBUTE_OFFLINE) == 0 &&
		(f.FileAttributes&windows.FILE_ATTRIBUTE_DIRECTORY != 0) == dir && (dir || f.NumberOfLinks == 1)
}
func closeHandles(h []windows.Handle) {
	for i := len(h) - 1; i >= 0; i-- {
		windows.CloseHandle(h[i])
	}
}
func (r *ExportRoot) Close() { r.mu.Lock(); defer r.mu.Unlock(); closeHandles(r.dirs); r.dirs = nil }
func newExportRoot(selected string) (*ExportRoot, error) {
	vol := filepath.VolumeName(selected)
	if len(vol) != 2 || vol[1] != ':' || len(selected) < 4 || selected[2] != '\\' || selected != filepath.Clean(selected) {
		return nil, fs.ErrPermission
	}
	for _, part := range strings.Split(selected[3:], "\\") {
		if !safeSegment(part) {
			return nil, fs.ErrPermission
		}
	}
	top, e := windows.UTF16PtrFromString(vol + "\\")
	if e != nil || windows.GetDriveType(top) != windows.DRIVE_FIXED {
		return nil, fs.ErrPermission
	}
	h, e := windows.CreateFile(top, windows.FILE_GENERIC_READ, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, nil, windows.OPEN_EXISTING,
		windows.FILE_FLAG_OPEN_REPARSE_POINT|windows.FILE_FLAG_BACKUP_SEMANTICS, 0)
	if e != nil {
		return nil, fs.ErrPermission
	}
	r := &ExportRoot{dirs: []windows.Handle{h}}
	info, e := attributes(h)
	if e != nil || !validInfo(h, info.VolumeSerialNumber, true) {
		r.Close()
		return nil, fs.ErrPermission
	}
	r.volume = info.VolumeSerialNumber
	r.leaf = filepath.Base(selected)
	for _, part := range strings.Split(selected[3:], "\\") {
		next, e := nativeChild(h, part, true)
		if e != nil {
			r.Close()
			return nil, fs.ErrPermission
		}
		r.dirs = append(r.dirs, next)
		if !validInfo(next, r.volume, true) {
			r.Close()
			return nil, fs.ErrPermission
		}
		h = next
	}
	return r, nil
}

type readOnlyHandle struct {
	file *os.File
	dir  []windows.Handle
	once sync.Once
	root *ExportRoot
}

func (r *readOnlyHandle) ReadAt(p []byte, off int64) (int, error) { return r.file.ReadAt(p, off) }
func (r *readOnlyHandle) Close() error {
	var e error
	r.once.Do(func() { e = r.file.Close(); closeHandles(r.dir); r.root.mu.RUnlock() })
	return e
}
func (r *ExportRoot) openRead(path string) (io.ReaderAt, error) {
	if len(path) < 2 || len(path) > 1024 || path[0] != '/' {
		return nil, fs.ErrPermission
	}
	parts := strings.Split(path[1:], "/")
	for _, part := range parts {
		if !safeSegment(part) {
			return nil, fs.ErrPermission
		}
	}
	r.mu.RLock()
	if len(r.dirs) == 0 {
		r.mu.RUnlock()
		return nil, fs.ErrClosed
	}
	h := r.dirs[len(r.dirs)-1]
	var opened []windows.Handle
	ok := false
	defer func() {
		if !ok {
			closeHandles(opened)
			r.mu.RUnlock()
		}
	}()
	for i, part := range parts {
		dir := i < len(parts)-1
		next, e := nativeChild(h, part, dir)
		if e != nil {
			return nil, fs.ErrPermission
		}
		opened = append(opened, next)
		if !validInfo(next, r.volume, dir) {
			return nil, fs.ErrPermission
		}
		h = next
	}
	f := os.NewFile(uintptr(h), "read-only export")
	if f == nil {
		return nil, fs.ErrPermission
	}
	ok = true
	return &readOnlyHandle{file: f, dir: opened[:len(opened)-1], root: r}, nil
}
