# Ruve Media 0.1.30 - restricted Windows SFTP helper source

This is a staging component, not an installed product. Built with Go 1.27.5,
github.com/pkg/sftp v1.13.13, golang.org/x/crypto v0.62.0 and
golang.org/x/sys v0.51.0. Vendored dependencies retain upstream licenses.
See https://pkg.go.dev/github.com/pkg/sftp@v1.13.13 and
https://pkg.go.dev/golang.org/x/crypto@v0.62.0/ssh .

Build on Windows x64: go build -mod=vendor -trimpath -o RuveSftp.exe .
Tests: go test -mod=vendor -v . The release server session implementation is
tested over in-memory transport; nothing opens the production port in tests.

There is a narrow vendor addition in request-server.go and read-only-raw-path.go:
for the explicit WithReadOnlyRawPathGuard opt-in only, reject packets before
normalization and extension dispatch, and enforce a 16-handle limit. This
fork is not a general SFTP library update. Keep upstream provenance, re-run
the raw-path fixture and audit the call order on dependency updates.

Requires a separate authenticated Windows controller. It receives one
bounded JSON line over redirected stdin, exits on EOF or another byte,
binds only an explicitly selected IPv4 private LAN or Tailscale interface,
accepts only the exact peer IP from the controller for one lease, and
uses P-256 key authentication and host-key pinning. The phone never receives
physical directory names. Shares are user-selected fixed Windows folders via
retained parent handles, with no shell, forwarding, upload, or mutations.
Limits: 4 roots, 16 path components/handles, 256 entries per directory,
8s SSH handshake, 10min maximum lease, 4MiB incoming and 72MiB outgoing encrypted
wire bytes. Android separately caps each file at 64MiB.
It does not install a service or firewall rule, and Bluetooth is unsupported.

Physical Android Keystore and a real listener controlled by the Windows
bridge are outside these tests. Actual symlink creation was unavailable
without changing privileges; hardlink, junction, ADS, swap and raw
dot-dot checks were exercised without escalation.


The accept window is 20 seconds after a lease is issued if no client connects.
