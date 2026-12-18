package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"encoding/base64"
	"golang.org/x/crypto/ssh"
	"strings"
	"testing"
)

func TestEnrollKeysAndBind(t *testing.T) {
	for _, v := range []struct {
		l, r string
		ok   bool
	}{
		{"192.168.2.12", "192.168.2.14", true}, {"100.70.2.12", "100.75.2.14", true}, {"192.168.2.12", "100.75.2.14", false},
		{"0.0.0.0", "192.168.2.14", false}, {"127.0.0.1", "127.0.0.2", false}, {"8.8.8.8", "8.8.8.9", false}, {"10.1.0.1", "10.1.0.1", false},
		{"::ffff:192.168.2.12", "192.168.2.14", false}, {"192.168.2.12:22", "192.168.2.14", false},
	} {
		_, _, ok := endpoints(v.l, v.r)
		if ok != v.ok {
			t.Fatal(v)
		}
	}
	h, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	b, _ := x509.MarshalPKCS8PrivateKey(h)
	s, _ := ssh.NewSignerFromKey(h)
	p := signer(t).PublicKey()
	c := config{HostKeyPkcs8Base64: base64.StdEncoding.EncodeToString(b), PublicKey: strings.TrimSpace(string(ssh.MarshalAuthorizedKey(p)))}
	server, client, e := keys(c)
	if e != nil || ssh.FingerprintSHA256(server.PublicKey()) != ssh.FingerprintSHA256(s.PublicKey()) || ssh.FingerprintSHA256(client) != ssh.FingerprintSHA256(p) {
		t.Fatal("P-256 enrollment mismatch", e)
	}
	c.PublicKey += " injected"
	if _, _, e := keys(c); e == nil {
		t.Fatal("noncanonical public key accepted")
	}
}
