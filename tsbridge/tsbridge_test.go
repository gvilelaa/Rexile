package tsbridge

import (
	"net"
	"net/netip"
	"testing"
	"time"

	"tailscale.com/net/connreject"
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

type quiet struct{ asked chan struct{} }

func (q quiet) InterfacesJSON() string {
	select {
	case q.asked <- struct{}{}:
	default:
	}
	return `[{"name":"wlan0","index":3,"mtu":1500,"up":true,"addrs":["192.168.1.7/24"]}]`
}
func (quiet) OnState(string)   {}
func (quiet) OnAuthURL(string) {}
func (quiet) OnLog(string)     {}

// The node has to look at the interfaces again as soon as the app says so.
func TestNetworkChangedLooksAgain(t *testing.T) {
	NetworkChanged() // Nothing runs yet, so this does nothing.
	q := quiet{asked: make(chan struct{}, 1)}
	if err := Start(t.TempDir(), "test", "http://127.0.0.1:1", false, q, q); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	proxy, err := netip.ParseAddrPort(ProxyAddr())
	if err != nil || !proxy.Addr().IsLoopback() || proxy.Port() == 0 || ProxyPassword() == "" {
		t.Fatal("expected a credentialed loopback proxy")
	}
	if _, err := StatusJSON(); err != nil {
		t.Fatalf("local status unavailable: %v", err)
	}
	// Let the questions that come with starting pass.
	for settled := false; !settled; {
		select {
		case <-q.asked:
		case <-time.After(3 * time.Second):
			settled = true
		}
	}
	NetworkChanged()
	select {
	case <-q.asked:
	case <-time.After(3 * time.Second):
		t.Fatal("the node didn't look at the network again")
	}
}

func TestRefusalExplainsOnlyThatDestination(t *testing.T) {
	if r := Refusal("100.64.0.1", 443); r != "" {
		t.Fatalf("a stopped node explained %q", r)
	}
	n := &node{refusals: map[netip.AddrPort]refusal{}}
	dst := netip.MustParseAddrPort("100.64.0.1:443")
	n.noteRefusal(connreject.Event{Direction: connreject.Outgoing, Source: connreject.SourceTSMPRecv, Reason: connreject.ReasonACL, Dst: dst})
	if r := n.refusedBy(dst); r != "acl" {
		t.Fatalf("reason = %q", r)
	}
	if r := n.refusedBy(netip.MustParseAddrPort("100.64.0.1:7297")); r != "" {
		t.Fatalf("another port explained %q", r)
	}
	// One that this node made up after a timeout isn't the peer's word.
	other := netip.MustParseAddrPort("100.64.0.2:443")
	n.noteRefusal(connreject.Event{Direction: connreject.Outgoing, Source: connreject.SourcePendOpenTimeout, Reason: connreject.ReasonTimeout, Dst: other})
	if r := n.refusedBy(other); r != "" {
		t.Fatalf("a timeout explained %q", r)
	}
	n.refusals[dst] = refusal{"acl", time.Now().Add(-time.Minute)}
	if r := n.refusedBy(dst); r != "" {
		t.Fatalf("an old refusal explained %q", r)
	}
}
