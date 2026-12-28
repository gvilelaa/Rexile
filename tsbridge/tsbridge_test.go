package tsbridge

import (
	"net"
	"testing"
)

func TestParseInterfaces(t *testing.T) {
	got, err := parseInterfaces(`[{"name":"wlan0","index":3,"mtu":1500,"up":true,"multicast":true,"addrs":["192.168.1.7/24","fe80::1/64","garbage"]}]`)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 1 || got[0].Name != "wlan0" || got[0].Flags&net.FlagUp == 0 {
		t.Fatalf("unexpected interface: %+v", got)
	}
	if n := len(got[0].AltAddrs); n != 2 {
		t.Fatalf("want 2 addresses, got %d", n)
	}
	if s := got[0].AltAddrs[0].String(); s != "192.168.1.7/24" {
		t.Fatalf("address = %q", s)
	}
}

func TestStoppedStatus(t *testing.T) {
	s, err := StatusJSON()
	if err != nil || s != `{"state":"Stopped","peers":[]}` {
		t.Fatalf("%q %v", s, err)
	}
	if ProxyAddr() != "" || ProxyPassword() != "" {
		t.Fatal("a stopped node must not expose a proxy")
	}
}
