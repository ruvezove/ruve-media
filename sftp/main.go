package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"time"
)

const port = 47762
const user = "ruvemedia"

type config struct {
	BindIp             string
	PeerIp             string
	HostKeyPkcs8Base64 string
	PublicKey          string
	ExpiresUnixMs      int64
	Roots              []string
}

var tailnet = netip.MustParsePrefix("100.64.0.0/10")

func route(a netip.Addr) int {
	if !a.Is4() || !a.IsGlobalUnicast() {
		return 0
	}
	if a.IsPrivate() {
		return 1
	}
	if tailnet.Contains(a) {
		return 2
	}
	return 0
}
func endpoints(local, remote string) (netip.Addr, netip.Addr, bool) {
	l, e := netip.ParseAddr(local)
	r, f := netip.ParseAddr(remote)
	return l, r, e == nil && f == nil && route(l) != 0 && route(l) == route(r) && l != r
}
func keys(c config) (ssh.Signer, ssh.PublicKey, error) {
	invalid := errors.New("invalid key")
	b, e := base64.StdEncoding.DecodeString(c.HostKeyPkcs8Base64)
	if e != nil || len(b) > 256 {
		return nil, nil, invalid
	}
	defer clear(b)
	k, e := x509.ParsePKCS8PrivateKey(b)
	if e != nil {
		return nil, nil, invalid
	}
	private, ok := k.(*ecdsa.PrivateKey)
	if !ok || private.Curve != elliptic.P256() {
		return nil, nil, invalid
	}
	host, e := ssh.NewSignerFromKey(private)
	if e != nil {
		return nil, nil, invalid
	}
	parts := strings.Split(c.PublicKey, " ")
	if len(parts) != 2 || parts[0] != ssh.KeyAlgoECDSA256 {
		return nil, nil, invalid
	}
	wire, e := base64.StdEncoding.DecodeString(parts[1])
	if e != nil || len(wire) > 128 {
		return nil, nil, invalid
	}
	pub, e := ssh.ParsePublicKey(wire)
	if e != nil || pub.Type() != ssh.KeyAlgoECDSA256 || strings.TrimSpace(string(ssh.MarshalAuthorizedKey(pub))) != c.PublicKey {
		return nil, nil, invalid
	}
	return host, pub, nil
}

type cappedConn struct {
	net.Conn
	remaining int64
	incoming  int64
}

func (c *cappedConn) Read(p []byte) (int, error) {
	if c.incoming <= 0 {
		return 0, io.ErrShortWrite
	}
	if int64(len(p)) > c.incoming {
		p = p[:c.incoming]
	}
	n, e := c.Conn.Read(p)
	c.incoming -= int64(n)
	return n, e
}
func (c *cappedConn) Write(p []byte) (int, error) {
	if int64(len(p)) > c.remaining {
		return 0, io.ErrShortWrite
	}
	n, e := c.Conn.Write(p)
	c.remaining -= int64(n)
	return n, e
}
func session(ctx context.Context, conn net.Conn, cfg *ssh.ServerConfig, exports virtualExports) {
	defer conn.Close()
	deadline, _ := ctx.Deadline()
	handshake := time.Now().Add(8 * time.Second)
	if deadline.Before(handshake) {
		handshake = deadline
	}
	conn.SetDeadline(handshake)
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	// The cap includes all SSH traffic and bounds the aggregate across this lease.
	sc, channels, requests, e := ssh.NewServerConn(&cappedConn{Conn: conn, remaining: 72 << 20, incoming: 4 << 20}, cfg)
	if e != nil {
		return
	}
	defer sc.Close()
	conn.SetDeadline(deadline)
	go ssh.DiscardRequests(requests)
	used := false
	for next := range channels {
		if used || next.ChannelType() != "session" {
			next.Reject(ssh.Prohibited, "unavailable")
			continue
		}
		used = true
		c, req, e := next.Accept()
		if e != nil {
			return
		}
		defer c.Close()
		accepted := false
		for r := range req {
			var sub struct{ Name string }
			if r.Type != "subsystem" || ssh.Unmarshal(r.Payload, &sub) != nil || sub.Name != "sftp" {
				r.Reply(false, nil)
				continue
			}
			if r.Reply(true, nil) != nil {
				return
			}
			accepted = true
			break
		}
		if !accepted {
			return
		}
		go ssh.DiscardRequests(req)
		go func() {
			for ch := range channels {
				ch.Reject(ssh.Prohibited, "unavailable")
			}
		}()
		s := sftp.NewRequestServer(c, sftp.Handlers{FileGet: exports, FilePut: exports, FileCmd: exports, FileList: exports}, sftp.WithReadOnlyRawPathGuard(exports.raw))
		defer s.Close()
		_ = s.Serve()
		return
	}
}
func serverConfig(ctx context.Context, host ssh.Signer, pub ssh.PublicKey) *ssh.ServerConfig {
	cfg := &ssh.ServerConfig{MaxAuthTries: 2, PublicKeyAuthAlgorithms: []string{ssh.KeyAlgoECDSA256}, PublicKeyCallback: func(meta ssh.ConnMetadata, k ssh.PublicKey) (*ssh.Permissions, error) {
		if ctx.Err() != nil || meta.User() != user || k.Type() != pub.Type() || !bytes.Equal(k.Marshal(), pub.Marshal()) {
			return nil, errors.New("unavailable")
		}
		return &ssh.Permissions{}, nil
	}}
	cfg.AddHostKey(host)
	return cfg
}
func run() error {
	errInvalid := errors.New("invalid configuration")
	in := bufio.NewReaderSize(os.Stdin, 8192)
	line, e := in.ReadSlice('\n')
	if e != nil {
		return errInvalid
	}
	defer clear(line)
	d := json.NewDecoder(bytes.NewReader(line))
	d.DisallowUnknownFields()
	var c config
	if d.Decode(&c) != nil || d.Decode(new(any)) != io.EOF || len(c.Roots) == 0 || len(c.Roots) > 4 {
		return errInvalid
	}
	clear(line)
	l, r, valid := endpoints(c.BindIp, c.PeerIp)
	if !valid {
		return errInvalid
	}
	deadline := time.UnixMilli(c.ExpiresUnixMs)
	now := time.Now()
	if !deadline.After(now) || deadline.After(now.Add(10*time.Minute)) {
		return errInvalid
	}
	host, pub, e := keys(c)
	if e != nil {
		return errInvalid
	}
	c.HostKeyPkcs8Base64 = ""
	ctx, cancel := context.WithDeadline(context.Background(), deadline)
	defer cancel()
	// Any byte or closure on the private parent pipe is revocation.
	go func() { _, _ = in.ReadByte(); cancel() }()
	exports := virtualExports{}
	for i, p := range c.Roots {
		root, e := newExportRoot(p)
		if e != nil {
			return errInvalid
		}
		defer root.Close()
		exports[fmt.Sprintf("folder-%d", i+1)] = root
	}
	cfg := serverConfig(ctx, host, pub)
	lc := net.ListenConfig{}
	listener, e := lc.Listen(ctx, "tcp4", net.JoinHostPort(l.String(), strconv.Itoa(port)))
	if e != nil {
		return errInvalid
	}
	defer listener.Close()
	tcp, ok := listener.(*net.TCPListener)
	if !ok {
		return errInvalid
	}
	if err := tcp.SetDeadline(time.Now().Add(20 * time.Second)); err != nil {
		return errInvalid
	}
	stop := context.AfterFunc(ctx, func() { listener.Close() })
	defer stop()
	if json.NewEncoder(os.Stdout).Encode(map[string]any{"hostKeySha256": ssh.FingerprintSHA256(host.PublicKey()), "port": port}) != nil {
		return errInvalid
	}
	for ctx.Err() == nil {
		c, e := listener.Accept()
		if e != nil {
			return e
		}
		peer, ok := c.RemoteAddr().(*net.TCPAddr)
		if !ok || peer.AddrPort().Addr().Unmap() != r {
			c.Close()
			continue
		}
		// One successful client connection; no reuse of an issued lease.
		session(ctx, c, cfg, exports)
		break
	}
	return nil
}
func main() {
	if run() != nil {
		os.Exit(1)
	}
}
