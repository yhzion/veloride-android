// Android denies apps the netlink route socket, so net.Interfaces always fails there and
// tsnet cannot start without a list. This gives it one synthetic interface with the source
// addresses the kernel picks for outbound traffic, which is enough to find local endpoints.
// Taken from velo-android (native/tailscale/android.go, MIT, Youngho Jeon).
package main

import (
	"errors"
	"net"

	"tailscale.com/net/netmon"
)

func init() { netmon.RegisterInterfaceGetter(outboundInterfaces) }

func outboundInterfaces() ([]netmon.Interface, error) {
	var addrs []net.Addr
	// Connecting a UDP socket sends nothing; the kernel only picks a route and a source.
	for network, probe := range map[string]string{"udp4": "8.8.8.8:53", "udp6": "[2001:4860:4860::8888]:53"} {
		c, err := net.Dial(network, probe)
		if err != nil {
			continue
		}
		ip := c.LocalAddr().(*net.UDPAddr).IP
		c.Close()
		if v4 := ip.To4(); v4 != nil {
			ip = v4
		}
		if !ip.IsLoopback() && !ip.IsUnspecified() {
			addrs = append(addrs, &net.IPNet{IP: ip, Mask: net.CIDRMask(len(ip)*8, len(ip)*8)})
		}
	}
	if len(addrs) == 0 {
		return nil, errors.New("no outbound route")
	}
	return []netmon.Interface{{
		Interface: &net.Interface{Index: 1, MTU: 1500, Name: "android", Flags: net.FlagUp | net.FlagRunning},
		AltAddrs:  addrs,
	}}, nil
}
