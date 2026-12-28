// Package tsbridge embeds a userspace Tailscale node in the app.
//
// The node never touches the device's VPN or routing table. Kotlin reaches the
// tailnet through a credentialed SOCKS5 proxy that listens on loopback only.
package tsbridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync"
	"time"

	"tailscale.com/envknob"
	_ "tailscale.com/feature/androidbin"
	_ "tailscale.com/feature/androiddns"
	"tailscale.com/ipn"
	"tailscale.com/net/connreject"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

// Listener receives node state changes. Calls arrive on arbitrary threads.
type Listener interface {
	OnState(state string)
	OnAuthURL(url string)
	OnLog(line string)
}

// InterfaceSource supplies the device's network interfaces, because Android
// doesn't let apps enumerate them over netlink. It returns a JSON array of
// {name, index, mtu, up, loopback, p2p, multicast, addrs: ["ip/prefix"]}.
type InterfaceSource interface {
	InterfacesJSON() string
}

type node struct {
	srv    *tsnet.Server
	cancel context.CancelFunc
	addr   string
	cred   string

	mu       sync.Mutex
	refusals map[netip.AddrPort]refusal
}

// refusal is why a peer last turned a connection away.
type refusal struct {
	reason string
	at     time.Time
}

// How long a refusal explains a failed dial. A dial gives up after 5 seconds.
const refusalAge = 10 * time.Second

func (n *node) noteRefusal(e connreject.Event) {
	if e.Direction != connreject.Outgoing || e.Source != connreject.SourceTSMPRecv {
		return
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	now := time.Now()
	for k, r := range n.refusals {
		if now.Sub(r.at) > refusalAge {
			delete(n.refusals, k)
		}
	}
	n.refusals[e.Dst] = refusal{string(e.Reason), now}
}

func (n *node) refusedBy(dst netip.AddrPort) string {
	n.mu.Lock()
	defer n.mu.Unlock()
	if r, ok := n.refusals[dst]; ok && time.Since(r.at) <= refusalAge {
		return r.reason
	}
	return ""
}

var (
	mu  sync.Mutex
	cur *node
)

type iface struct {
	Name      string   `json:"name"`
	Index     int      `json:"index"`
	MTU       int      `json:"mtu"`
	Up        bool     `json:"up"`
	Loopback  bool     `json:"loopback"`
	P2P       bool     `json:"p2p"`
	Multicast bool     `json:"multicast"`
	Addrs     []string `json:"addrs"`
}

func parseInterfaces(raw string) ([]netmon.Interface, error) {
	var list []iface
	if err := json.Unmarshal([]byte(raw), &list); err != nil {
		return nil, err
	}
	out := make([]netmon.Interface, 0, len(list))
	for _, i := range list {
		ni := &net.Interface{Name: i.Name, Index: i.Index, MTU: i.MTU}
		if i.Up {
			ni.Flags |= net.FlagUp | net.FlagRunning
		}
		if i.Loopback {
			ni.Flags |= net.FlagLoopback
		}
		if i.P2P {
			ni.Flags |= net.FlagPointToPoint
		}
		if i.Multicast {
			ni.Flags |= net.FlagMulticast
		}
		addrs := []net.Addr{}
		for _, a := range i.Addrs {
			p, err := netip.ParsePrefix(a)
			if err != nil {
				continue
			}
			addrs = append(addrs, &net.IPNet{
				IP:   p.Addr().AsSlice(),
				Mask: net.CIDRMask(p.Bits(), p.Addr().BitLen()),
			})
		}
		out = append(out, netmon.Interface{Interface: ni, AltAddrs: addrs})
	}
	return out, nil
}

// Start brings the node up in the background. It returns as soon as the local
// proxy listens; watch Listener for "Running". Starting twice is a no-op.
func Start(dir, hostname, controlURL string, shareLogs bool, src InterfaceSource, l Listener) error {
	mu.Lock()
	defer mu.Unlock()
	if cur != nil {
		return nil
	}
	if !shareLogs {
		// Rexile has no telemetry, so keep Tailscale's log upload off as well.
		envknob.SetNoLogsNoSupport()
	}
	os.Setenv("HOME", dir)
	os.Setenv("TMPDIR", dir)
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		return parseInterfaces(src.InterfacesJSON())
	})

	srv := &tsnet.Server{
		Dir:        dir,
		Hostname:   hostname,
		ControlURL: controlURL,
		Logf:       func(string, ...any) {},
		UserLogf: func(format string, args ...any) {
			l.OnLog(strings.TrimSpace(fmt.Sprintf(format, args...)))
		},
	}
	if err := srv.Start(); err != nil {
		srv.Close()
		return err
	}
	addr, cred, _, err := srv.Loopback()
	if err != nil {
		srv.Close()
		return err
	}
	ctx, cancel := context.WithCancel(context.Background())
	cur = &node{srv: srv, cancel: cancel, addr: addr, cred: cred, refusals: map[netip.AddrPort]refusal{}}
	// Not part of the Engine interface, so a Tailscale update can take it away. Failures then go unexplained.
	if eng, ok := srv.Sys().Engine.Get().(interface {
		SetConnRejectCallback(func(connreject.Event))
	}); ok {
		eng.SetConnRejectCallback(cur.noteRefusal)
	}
	go watch(ctx, srv, l)
	return nil
}

func watch(ctx context.Context, srv *tsnet.Server, l Listener) {
	for ctx.Err() == nil {
		if err := watchOnce(ctx, srv, l); err != nil && ctx.Err() == nil {
			l.OnLog("watch: " + err.Error())
			time.Sleep(time.Second)
		}
	}
}

func watchOnce(ctx context.Context, srv *tsnet.Server, l Listener) error {
	lc, err := srv.LocalClient()
	if err != nil {
		return err
	}
	w, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		return err
	}
	defer w.Close()
	for {
		n, err := w.Next()
		if err != nil {
			return err
		}
		if n.BrowseToURL != nil && *n.BrowseToURL != "" {
			l.OnAuthURL(*n.BrowseToURL)
		}
		if n.State != nil {
			l.OnState(n.State.String())
			if *n.State == ipn.NeedsLogin {
				// Asks control for a sign-in link, which arrives as BrowseToURL.
				if err := lc.StartLoginInteractive(ctx); err != nil {
					l.OnLog("login: " + err.Error())
				}
			}
		}
	}
}

// NetworkChanged tells the node to look at the device's networks again. Go
// can't watch them on Android, where it otherwise checks every 10 minutes.
func NetworkChanged() {
	mu.Lock()
	n := cur
	mu.Unlock()
	if n == nil {
		return
	}
	if mon, ok := n.srv.Sys().NetMon.GetOK(); ok {
		mon.InjectEvent()
	}
}

// ProxyAddr is the loopback SOCKS5 address, or "" when the node is stopped.
func ProxyAddr() string {
	mu.Lock()
	defer mu.Unlock()
	if cur == nil {
		return ""
	}
	return cur.addr
}

// ProxyPassword authenticates the SOCKS5 user "tsnet".
func ProxyPassword() string {
	mu.Lock()
	defer mu.Unlock()
	if cur == nil {
		return ""
	}
	return cur.cred
}

type peerJSON struct {
	Name    string `json:"name"`
	DNSName string `json:"dnsName"`
	IP      string `json:"ip"`
	OS      string `json:"os"`
	Online  bool   `json:"online"`
	Direct  string `json:"direct"`
	Relay   string `json:"relay"`
}

type statusJSON struct {
	State   string     `json:"state"`
	DNSName string     `json:"dnsName"`
	IP      string     `json:"ip"`
	User    string     `json:"user"`
	Tailnet string     `json:"tailnet"`
	Relay   string     `json:"relay"`
	Peers   []peerJSON `json:"peers"`
}

// StatusJSON describes this device and its peers.
func StatusJSON() (string, error) {
	mu.Lock()
	n := cur
	mu.Unlock()
	if n == nil {
		return `{"state":"Stopped","peers":[]}`, nil
	}
	lc, err := n.srv.LocalClient()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	st, err := lc.Status(ctx)
	if err != nil {
		return "", err
	}
	out := statusJSON{State: st.BackendState, Peers: []peerJSON{}}
	if st.Self != nil {
		out.DNSName = strings.TrimSuffix(st.Self.DNSName, ".")
		out.Relay = st.Self.Relay
		if len(st.Self.TailscaleIPs) > 0 {
			out.IP = st.Self.TailscaleIPs[0].String()
		}
		if u, ok := st.User[st.Self.UserID]; ok {
			out.User = u.LoginName
		}
	}
	if st.CurrentTailnet != nil {
		out.Tailnet = st.CurrentTailnet.Name
	}
	for _, p := range st.Peer {
		pj := peerJSON{
			Name: p.HostName, DNSName: strings.TrimSuffix(p.DNSName, "."),
			OS: p.OS, Online: p.Online, Direct: p.CurAddr, Relay: p.Relay,
		}
		if len(p.TailscaleIPs) > 0 {
			pj.IP = p.TailscaleIPs[0].String()
		}
		out.Peers = append(out.Peers, pj)
	}
	b, err := json.Marshal(out)
	return string(b), err
}

// Refusal says why the peer at host, a name or an address, just turned away a
// connection to port: "acl" for the tailnet's access rules, "shields" when it
// takes no connections at all, or "" when it didn't say.
func Refusal(host string, port int) string {
	mu.Lock()
	n := cur
	mu.Unlock()
	if n == nil {
		return ""
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		return n.refusedBy(netip.AddrPortFrom(ip, uint16(port)))
	}
	lc, err := n.srv.LocalClient()
	if err != nil {
		return ""
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	st, err := lc.Status(ctx)
	if err != nil {
		return ""
	}
	for _, p := range st.Peer {
		if !strings.EqualFold(strings.TrimSuffix(p.DNSName, "."), strings.TrimSuffix(host, ".")) {
			continue
		}
		for _, ip := range p.TailscaleIPs {
			if r := n.refusedBy(netip.AddrPortFrom(ip, uint16(port))); r != "" {
				return r
			}
		}
	}
	return ""
}

// Stop shuts the node down and keeps its sign-in.
func Stop() {
	mu.Lock()
	n := cur
	cur = nil
	mu.Unlock()
	if n != nil {
		n.cancel()
		n.srv.Close()
	}
}

// Logout signs the device out of its tailnet and stops the node.
func Logout() error {
	mu.Lock()
	n := cur
	mu.Unlock()
	if n == nil {
		return errors.New("tailscale isn't running")
	}
	lc, err := n.srv.LocalClient()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	err = lc.Logout(ctx)
	Stop()
	return err
}
